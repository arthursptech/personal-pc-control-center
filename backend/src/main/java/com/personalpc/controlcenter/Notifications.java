package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class Notifications {
    private static final Logger LOG = LoggerFactory.getLogger(Notifications.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final URI topic;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    Notifications(JdbcTemplate jdbc, ObjectMapper mapper, TransactionTemplate transactions,
                  @Value("${control-center.ntfy-url}") String topic) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.transactions = transactions;
        this.topic = topic.isBlank() ? null : URI.create(topic);
        if (this.topic != null && (!("https".equals(this.topic.getScheme()) || "http".equals(this.topic.getScheme()))
                || this.topic.getHost() == null || this.topic.getPath().isBlank() || "/".equals(this.topic.getPath()))) {
            throw new IllegalArgumentException("NTFY_URL must be a full HTTP(S) topic URL");
        }
    }

    void enqueue(String title, Object payload) {
        if (topic != null) {
            jdbc.update("INSERT INTO notification_outbox (title, payload) VALUES (?, CAST(? AS jsonb))",
                    title, mapper.valueToTree(payload).toString());
        }
    }

    @Scheduled(fixedDelay = 1000)
    void publish() {
        if (topic == null) {
            return;
        }
        for (int i = 0; i < 5; i++) {
            if (!Boolean.TRUE.equals(transactions.execute(status -> publishNext()))) {
                return;
            }
        }
    }

    private boolean publishNext() {
        var pending = jdbc.query("""
                SELECT id, title, payload::text, attempts FROM notification_outbox
                WHERE next_attempt_at <= now()
                ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, (row, index) -> new Pending(row.getLong(1), row.getString(2), row.getString(3), row.getInt(4)));
        if (pending.isEmpty()) {
            return false;
        }
        var message = pending.getFirst();
        try {
            var text = NotificationText.format(mapper.readTree(message.payload()));
            var request = HttpRequest.newBuilder(topic).timeout(Duration.ofSeconds(5))
                    .header("Title", text.title())
                    .header("Content-Type", "text/plain; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(text.body()))
                    .build();
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status >= 200 && status < 300) {
                jdbc.update("DELETE FROM notification_outbox WHERE id = ?", message.id());
                return true;
            }
            LOG.warn("ntfy returned HTTP {} for notification {}", status, message.id());
        } catch (IOException e) {
            LOG.warn("ntfy request failed for notification {}: {}", message.id(), e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        int delaySeconds = Math.min(3600, 5 << Math.min(message.attempts(), 10));
        jdbc.update("""
                UPDATE notification_outbox SET attempts = attempts + 1,
                    next_attempt_at = now() + make_interval(secs => ?) WHERE id = ?
                """, delaySeconds, message.id());
        return true;
    }

    private record Pending(long id, String title, String payload, int attempts) {}
}
