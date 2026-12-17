package com.pc.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pc.collector.transport.CloudClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class ShutdownAgent implements Runnable {
    private final UUID boot = UUID.randomUUID();
    private final Path keyFile;
    private final CloudClient cloud;
    private final ObjectMapper mapper;
    private volatile Processes latest;
    private SteamQueue steam;
    private volatile JsonNode job;
    private record Processes(long at, Set<String> names) {}

    ShutdownAgent(Path home, CloudClient cloud, ObjectMapper mapper) {
        keyFile = home.resolve("shutdown-agent.key");
        this.cloud = cloud;
        this.mapper = mapper;
    }

    void update(JsonNode processes) {
        if (job == null) return;
        var names = new HashSet<String>();
        for (var process : processes) names.add(process.path("name").asText().toLowerCase(Locale.ROOT));
        latest = new Processes(System.nanoTime(),names);
    }

    private String condition(JsonNode plan) throws IOException {
        String mode = plan.path("mode").asText();
        if (mode.equals("NOW") || mode.equals("TIMER")) return "READY";
        var snapshot = latest;
        if (snapshot == null || snapshot.names.size() < 5 || System.nanoTime()-snapshot.at > 3500000000L) return "UNKNOWN";
        if (mode.equals("APP")) return snapshot.names.contains(plan.path("app").asText().toLowerCase(Locale.ROOT)) ? "BUSY" : "DONE";
        if (mode.equals("STEAM") && snapshot.names.contains("steam.exe")) {
            if (steam == null) {
                String root = com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(
                        com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE, "SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath");
                steam = new SteamQueue(Path.of(root));
            }
            return steam.check();
        }
        return "UNKNOWN";
    }

    @Override public void run() {
        if (!Files.isRegularFile(keyFile)) return;
        try {
            String key = Files.readString(keyFile).strip();
            if (key.length() < 32) return;
            while (!Thread.currentThread().isInterrupted()) {
                try { tick(key); }
                catch (IOException | RuntimeException error) {
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                            "Shutdown check unavailable: " + error.getClass().getSimpleName());
                }
                TimeUnit.SECONDS.sleep(job == null ? 5 : 2);
            }
        } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        catch (IOException error) { System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,"Controls disabled"); }
    }

    private void tick(String key) throws IOException, InterruptedException {
        String condition = job == null ? "IDLE" : condition(job.path("plan"));
        UUID nonce = UUID.randomUUID();
        var report = mapper.createObjectNode().put("agent",boot.toString()).put("nonce",nonce.toString())
                .put("timestamp",System.currentTimeMillis()).put("condition",condition);
        if (job != null) report.set("id",job.path("id"));
        long start = System.nanoTime();
        var reply = cloud.shutdownPoll(mapper,report,key,nonce);
        if (reply.path("execute").asBoolean()) {
            boolean allowed = job != null && reply.path("id").equals(job.path("id"))
                    && reply.path("plan").equals(job.path("plan")) && (condition.equals("READY") || condition.equals("DONE"))
                    && condition.equals(condition(job.path("plan"))) && System.nanoTime()-start < 4000000000L;
            job = null;
            steam = null;
            if (allowed) {
                // The cancellable countdown has already elapsed. Never force applications closed.
                Path exe = Path.of(System.getenv("SystemRoot"), "System32", "shutdown.exe");
                new ProcessBuilder(exe.toString(),"/s","/t","0").start();
            }
        } else {
            if (job == null || !reply.path("id").equals(job.path("id"))) steam = null;
            job = reply.path("id").isTextual() ? reply : null;
        }
    }
}
