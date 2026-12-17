package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ShutdownControllerTest {
    final Clock clock = mock(Clock.class);
    final ObjectMapper mapper = new ObjectMapper();
    final UUID agent = UUID.randomUUID();
    final String key = "a".repeat(44);
    final ShutdownController controls;
    long now = 1000000;

    ShutdownControllerTest() throws Exception {
        when(clock.millis()).thenAnswer(call -> now);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("secret".getBytes()));
        controls = new ShutdownController(hash,key,mapper,mock(Notifications.class),clock);
    }

    boolean poll(UUID id, String condition) throws Exception {
        byte[] data = mapper.writeValueAsBytes(new ShutdownController.Poll(agent,UUID.randomUUID(),now,id,condition));
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(),"HmacSHA256"));
        mac.update("poll:".getBytes());
        String signature = HexFormat.of().formatHex(mac.doFinal(data));
        var response = controls.poll(signature,data);
        assertThrows(ResponseStatusException.class, () -> controls.poll(signature,data));
        return mapper.readTree(response.getBody()).path("execute").asBoolean();
    }

    @Test void confirmationLeaseAndCancellation() throws Exception {
        var plan = new ShutdownController.Plan("NOW",0,null);
        assertThrows(ResponseStatusException.class, () -> controls.create("secret",plan));
        assertFalse(poll(null,"IDLE"));
        assertThrows(ResponseStatusException.class, () -> controls.create("wrong",plan));
        var id = controls.create("secret",plan).id();
        assertThrows(ResponseStatusException.class, () -> controls.create("secret",plan));
        now += 14000;
        assertFalse(poll(id,"READY"));
        controls.cancel("secret",id);
        now += 17000;
        assertFalse(poll(id,"READY"));
        id = controls.create("secret",plan).id();
        now += 31000;
        assertFalse(poll(id,"READY"));
        assertNull(controls.status().id());
    }

    @Test void timerDispatchesOnce() throws Exception {
        poll(null,"IDLE");
        var id = controls.create("secret",new ShutdownController.Plan("TIMER",1,null)).id();
        for (int i=0;i<5;i++) { now+=10000; assertFalse(poll(id,"READY")); }
        now += 10000;
        assertTrue(poll(id,"READY"));
        assertFalse(poll(id,"READY"));
    }

    @Test void requiresBusyThenUninterruptedCompletion() throws Exception {
        poll(null,"IDLE");
        var plan = new ShutdownController.Plan("APP",0,"editor.exe");
        var id = controls.create("secret",plan).id();
        assertFalse(poll(id,"DONE"));
        assertNull(controls.status().id());
        id = controls.create("secret",plan).id();
        assertFalse(poll(id,"BUSY"));
        assertFalse(poll(id,"DONE"));
        now += 14000;
        assertFalse(poll(id,"BUSY"));
        assertNull(controls.status().seconds());
        assertFalse(poll(id,"DONE"));
        for(int i=0;i<3;i++) { now+=9999; assertFalse(poll(id,"DONE")); }
        now+=3;
        assertTrue(poll(id,"DONE"));
    }
}
