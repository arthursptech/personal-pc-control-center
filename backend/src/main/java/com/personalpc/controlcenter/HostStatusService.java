package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
final class HostStatusService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    HostStatusService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    record HostStatus(String status, Instant lastSeenAt, TelemetryBatch.Driver activeDriver, JsonNode lastSnapshot) {}

    HostStatus status() {
        return jdbc.queryForObject("""
                SELECT h.status, h.last_seen_at, d.adrenalin_ver, d.driver_build, CAST(h.last_snapshot AS text)
                FROM host_status h
                LEFT JOIN driver_versions d ON d.id = h.driver_id
                WHERE h.host_id = 'main-gaming-pc'
                """, (row, index) -> {
                    String version = row.getString(3);
                    TelemetryBatch.Driver driver = version == null ? null
                            : new TelemetryBatch.Driver(version, row.getString(4));
                    String snapshot = row.getString(5);
                    try {
                        return new HostStatus(row.getString(1), SqlRows.instant(row, 2), driver,
                                snapshot == null ? null : mapper.reader().readTree(snapshot));
                    } catch (java.io.IOException e) {
                        throw new java.sql.SQLException("Invalid host snapshot", e);
                    }
                });
    }
}
