package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
final class LiveWebSocket extends TextWebSocketHandler {
    private static final long AUTH_TIMEOUT_NANOS = Duration.ofSeconds(5).toNanos();
    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final java.util.ArrayDeque<TelemetryBatch.Sample> pending = new java.util.ArrayDeque<>();
    private java.time.Instant latest = java.time.Instant.EPOCH;
    private final ApiKey apiKey;
    private final HostStatusService host;
    private final ObjectMapper mapper;

    LiveWebSocket(ApiKey apiKey, HostStatusService host, ObjectMapper mapper) {
        this.apiKey = apiKey;
        this.host = host;
        this.mapper = mapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(4096);
        clients.put(session.getId(), new Client(session));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        Client client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        synchronized (client) {
            if (client.authenticated || client.expired() || !apiKey.matches(message.getPayload())) {
                client.session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            client.authenticated = true;
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        clients.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws IOException {
        clients.remove(session.getId());
        session.close(CloseStatus.SERVER_ERROR);
    }

    // Pace the newest batch at sensor cadence. A reconnect never plays back a WAN backlog.
    synchronized void received(TelemetryBatch batch) {
        pending.clear();
        var samples = batch.samples();
        for (var sample : samples.subList(Math.max(0, samples.size() - 10), samples.size())) {
            if (sample.recordedAt().isAfter(latest)) {
                latest = sample.recordedAt();
                if (latest.isAfter(java.time.Instant.now().minusSeconds(12))) {
                    pending.add(sample);
                }
            }
        }
    }

    private synchronized void pace(com.fasterxml.jackson.databind.node.ObjectNode status) {
        if (!"ONLINE".equals(status.path("status").asText())) {
            pending.clear();
        } else if (!pending.isEmpty()) {
            status.set("lastSnapshot", pending.removeFirst().data());
        }
    }

    @Scheduled(fixedRate = 1000)
    void publish() throws IOException {
        for (Client client : clients.values()) {
            synchronized (client) {
                if (!client.authenticated && client.expired()) {
                    close(client, CloseStatus.POLICY_VIOLATION);
                }
            }
        }
        if (clients.values().stream().noneMatch(client -> client.authenticated)) {
            synchronized (this) { pending.clear(); }
            return;
        }

        com.fasterxml.jackson.databind.node.ObjectNode status = mapper.valueToTree(host.status());
        pace(status);
        var event = mapper.createObjectNode();
        event.put("type", "OFFLINE".equals(status.path("status").asText()) ? "PC_OFFLINE" : "HOST_STATUS");
        event.setAll(status);
        String payload = mapper.writeValueAsString(event);
        for (Client client : clients.values()) {
            synchronized (client) {
                if (client.authenticated && ("ONLINE".equals(status.path("status").asText())
                        || !payload.equals(client.lastPayload))) {
                    try {
                        client.session.sendMessage(new TextMessage(payload));
                        client.lastPayload = payload;
                    } catch (IOException | RuntimeException e) {
                        close(client, CloseStatus.SERVER_ERROR);
                    }
                }
            }
        }
    }

    private void close(Client client, CloseStatus status) {
        clients.remove(client.session.getId(), client);
        try {
            client.session.close(status);
        } catch (IOException ignored) {
            // A failed connection cannot receive further updates.
        }
    }

    private static final class Client {
        final WebSocketSession session;
        final long openedAt = System.nanoTime();
        volatile boolean authenticated;
        String lastPayload;

        Client(WebSocketSession session) {
            this.session = new ConcurrentWebSocketSessionDecorator(session, 5000, 2 * 1024 * 1024);
        }

        boolean expired() {
            return System.nanoTime() - openedAt >= AUTH_TIMEOUT_NANOS;
        }
    }
}
