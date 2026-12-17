package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class Anomalies {
    private final JdbcTemplate jdbc;
    private final Notifications notifications;
    private final ObjectMapper mapper;
    private final SqlRows rows;

    Anomalies(JdbcTemplate jdbc, Notifications notifications, ObjectMapper mapper, SqlRows rows) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.mapper = mapper;
        this.rows = rows;
    }

    void record(String type, String severity, Instant time, Long sessionId, JsonNode process,
                String message, Map<String, ?> details, boolean deduplicate) {
        String name = process == null ? null : process.path("name").asText();
        if (deduplicate) {
            boolean alreadyReported = Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM process_anomalies WHERE anomaly_type = ?
                          AND lower(process_name) IS NOT DISTINCT FROM lower(CAST(? AS text))
                          AND detected_at > ? AND detected_at <= ?
                    )
                    """, Boolean.class, type, name, SqlRows.timestamp(time.minusSeconds(900)),
                    SqlRows.timestamp(time)));
            if (alreadyReported) {
                return;
            }
        }
        var entry = jdbc.queryForObject("""
                INSERT INTO process_anomalies (anomaly_type, severity, detected_at, session_id, process_name, pid,
                    executable_path, message, details, peak_cpu_pct, peak_ram_mb, peak_gpu_pct, duration_seconds)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?)
                RETURNING *
                """, rows, type, severity, SqlRows.timestamp(time), sessionId, name,
                process == null ? null : process.path("pid").longValue(),
                    process == null ? null : process.path("path").textValue(),
                    message, mapper.valueToTree(details).toString(), details.get("peakCpuPct"),
                    details.get("peakRamMb"), details.get("peakGpuPct"), details.get("durationSeconds") == null
                            ? 0 : details.get("durationSeconds"));
        if (sessionId != null) {
            jdbc.update("UPDATE game_sessions SET anomaly_count = anomaly_count + 1 WHERE id = ?", sessionId);
        }
        notifications.enqueue("PC anomaly: " + type, entry);
    }
}
