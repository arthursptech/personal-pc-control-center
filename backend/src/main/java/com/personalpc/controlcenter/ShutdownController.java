package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** One PC and one volatile plan. Restarts and missed leases disarm it. */
@RestController
@RequestMapping("/api/v1/shutdown")
class ShutdownController {
    private final String digest, agentKey;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Notifications notifications;
    private final Map<UUID,Long> seen = new HashMap<>();
    private UUID agent, id;
    private long last, expires, due;
    private String phase = "Idle";
    private Plan plan;
    private boolean observed;

    record Plan(String mode, int minutes, String app) {}
    record Status(boolean available, UUID id, Plan plan, String phase, Long seconds) {}
    record Poll(UUID agent, UUID nonce, long timestamp, UUID id, String condition) {}
    record Reply(UUID id, Plan plan, boolean execute) {}

    @org.springframework.beans.factory.annotation.Autowired
    ShutdownController(@Value("${SHUTDOWN_KEY_HASH:}") String digest, @Value("${SHUTDOWN_AGENT_KEY:}") String agentKey,
                       ObjectMapper mapper, Notifications notifications) {
        this(digest,agentKey,mapper,notifications,Clock.systemUTC());
    }

    ShutdownController(String digest, String agentKey, ObjectMapper mapper, Notifications notifications, Clock clock) {
        this.digest = digest;
        this.agentKey = agentKey;
        this.mapper = mapper;
        this.notifications = notifications;
        this.clock = clock;
    }

    private static void require(boolean ok, HttpStatus code) {
        if (!ok) throw new ResponseStatusException(code);
    }

    private void authorize(String key) throws Exception {
        byte[] supplied = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        require(digest.matches("[a-fA-F0-9]{64}") && MessageDigest.isEqual(HexFormat.of().parseHex(digest),supplied), HttpStatus.FORBIDDEN);
    }

    private void clear(String result) {
        id = null;
        plan = null;
        due = 0;
        observed = false;
        phase = result;
    }

    private boolean available(long now) {
        boolean online = agent != null && now >= last && now - last <= 15000;
        if (id != null && (!online || now >= expires)) clear("Expired");
        return online && digest.length() == 64;
    }

    @GetMapping
    synchronized Status status() {
        long now = clock.millis();
        return new Status(available(now), id, plan, phase, due == 0 ? null : Math.max(0, (due-now+999)/1000));
    }

    @PostMapping
    synchronized Status create(@RequestHeader(value="X-Control-Key", defaultValue="") String key, @RequestBody Plan input) throws Exception {
        authorize(key);
        long now = clock.millis();
        require(available(now) && id == null, HttpStatus.CONFLICT);
        require(input.mode != null && switch (input.mode) {
            case "NOW", "STEAM" -> input.minutes == 0;
            case "TIMER" -> input.minutes >= 1 && input.minutes <= 1440;
            case "APP" -> input.minutes == 0 && input.app != null && input.app.matches("(?i)[a-z0-9_][a-z0-9_. ()+-]{0,110}[.]exe");
            default -> false;
        }, HttpStatus.BAD_REQUEST);
        plan = new Plan(input.mode, input.minutes, input.mode.equals("APP") ? input.app : null);
        id = UUID.randomUUID();
        expires = now + 86460000;
        due = switch (plan.mode) {
            case "NOW" -> now + 30000;
            case "TIMER" -> now + plan.minutes * 60000L;
            default -> 0;
        };
        phase = due == 0 ? "Checking condition" : "Scheduled";
        if (plan.mode.equals("NOW")) countdown();
        return status();
    }

    @PostMapping("/{target}/cancel")
    synchronized Status cancel(@RequestHeader(value="X-Control-Key", defaultValue="") String key, @PathVariable UUID target) throws Exception {
        authorize(key);
        require(target.equals(id), HttpStatus.CONFLICT);
        clear("Cancelled");
        return status();
    }

    private void countdown() {
        phase = "Final countdown";
        try {
            notifications.enqueue("PC shutdown", Map.of("message", "Shutdown countdown started. Open Live to cancel within 30 seconds."));
        } catch (RuntimeException e) {
            clear("Cancelled: notification service unavailable");
        }
    }

    private byte[] sign(String prefix, byte[] bytes) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(agentKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(prefix.getBytes(StandardCharsets.UTF_8));
        return mac.doFinal(bytes);
    }

    @PostMapping(value="/poll", produces="application/json")
    synchronized ResponseEntity<byte[]> poll(@RequestHeader(value="X-Agent-Mac",defaultValue="") String signature,
                                             @RequestBody byte[] body) throws Exception {
        require(agentKey.length() >= 32 && signature.matches("[0-9a-f]{64}") && body.length < 2048 &&
                MessageDigest.isEqual(sign("poll:",body),HexFormat.of().parseHex(signature)), HttpStatus.FORBIDDEN);
        Poll p = mapper.readValue(body, Poll.class);
        long now = clock.millis();
        seen.values().removeIf(t -> t < now);
        require(p.agent != null && p.nonce != null && p.timestamp >= now-10000 && p.timestamp <= now+10000 &&
                seen.putIfAbsent(p.nonce, now+21000) == null, HttpStatus.FORBIDDEN);
        available(now);
        if (id != null && !p.agent.equals(agent)) clear("Cancelled: collector restarted");
        agent = p.agent;
        last = now;
        Reply result = advance(p, now);
        byte[] json = mapper.writeValueAsBytes(result);
        return ResponseEntity.ok().header("X-Agent-Mac",HexFormat.of().formatHex(sign("reply:"+p.nonce+":",json))).body(json);
    }

    private Reply advance(Poll p, long now) {
        if (id != null && id.equals(p.id)) {
            boolean smart = plan.mode.equals("APP") || plan.mode.equals("STEAM");
            if (smart && "BUSY".equals(p.condition)) {
                observed = true;
                due = 0;
                phase = "Waiting for completion";
            } else if (smart && (!observed || !"DONE".equals(p.condition))) {
                clear("Cancelled: no active task or tracking unavailable");
            } else if (!smart && !"READY".equals(p.condition)) {
                clear("Cancelled: collector unavailable");
            } else if (due == 0 || (due-now <= 30000 && !phase.equals("Final countdown"))) {
                due = now + 30000;
                countdown();
            } else if (now >= due) {
                Reply once = new Reply(id,plan,true);
                clear("Shutdown requested");
                return once;
            }
        }
        return new Reply(id,plan,false);
    }
}
