package com.personalpc.controlcenter;

import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.personalpc.controlcenter.SqlRows.timestamp;

@Service
class TelemetryService {
    static final long WARMUP_SECONDS = 15;
    static final long COOLDOWN_SECONDS = 10;
    private static final String HOST = "main-gaming-pc";
    private final JdbcTemplate jdbc;
    private final SessionReports reports;
    private final ProcessMonitor processes;

    TelemetryService(JdbcTemplate jdbc, SessionReports reports, ProcessMonitor processes) {
        this.jdbc = jdbc;
        this.reports = reports;
        this.processes = processes;
    }

    record Receipt(boolean duplicate, int acceptedSamples) {}

    @Transactional
    Receipt receive(TelemetryBatch batch) {
        HostState host = lockHost();
        Instant receivedAt = Instant.now();
        expireOffline(host, receivedAt);
        int claimed = jdbc.update("""
                INSERT INTO telemetry_batches (batch_id, received_at) VALUES (?, ?) ON CONFLICT DO NOTHING
                """, batch.id(), timestamp(receivedAt));
        host.status = "ONLINE";
        host.lastSeenAt = receivedAt;
        if (claimed == 0) {
            saveHost(host);
            return new Receipt(true, 0);
        }

        long driverId = driver(batch.driver(), receivedAt);
        if (batch.samples().isEmpty()) {
            host.driverId = driverId;
        }
        ProcessMonitor.Window window = null;
        var games = new HashMap<String, TrackedGame>();
        int accepted = 0;
        for (var sample : batch.samples()) {
            var health = sample.data().path("hardwareHealth");
            if (health.isObject()) {
                jdbc.update("""
                        INSERT INTO hardware_health(recorded_at,report) VALUES (?,CAST(? AS jsonb))
                        ON CONFLICT(singleton) DO UPDATE SET recorded_at=excluded.recorded_at, report=excluded.report
                        WHERE excluded.recorded_at > hardware_health.recorded_at
                        """, timestamp(sample.recordedAt()), health.toString());
            }
            boolean current = host.lastRecordedAt == null || sample.recordedAt().isAfter(host.lastRecordedAt);
            if (!current) {
                accepted += insertSample(sample, driverId, historicalSession(sample, driverId), false);
                continue;
            }
            if (window == null) {
                window = processes.load(sample.recordedAt());
            }
            TrackedGame game = sample.game() == null ? null
                    : games.computeIfAbsent(sample.game().executableName().toLowerCase(Locale.ROOT),
                            key -> game(sample.game()));
            Long sessionId = advance(host, game, driverId, sample.recordedAt(), receivedAt);
            accepted += insertSample(sample, driverId, sessionId, sessionId != null);
            processes.observe(window, sample, sessionId, sessionId != null);
            host.lastRecordedAt = sample.recordedAt();
            host.lastSnapshot = sample.data().toString();
            host.driverId = driverId;
        }
        saveHost(host);
        if (accepted > 0) {
            // Late readings also change the next interval, possibly across a bucket boundary.
            var buckets = new java.util.TreeSet<Long>();
            for (var sample : batch.samples()) {
                long t = sample.recordedAt().getEpochSecond();
                buckets.add(t / 900 * 900);
                buckets.add((t + 2) / 900 * 900);
            }
            jdbc.batchUpdate("""
                    INSERT INTO energy_totals(bucket) VALUES (to_timestamp(?))
                    ON CONFLICT(bucket) DO UPDATE SET seconds=NULL WHERE energy_totals.seconds IS NOT NULL
                    """, buckets, 100, (ps, bucket) -> ps.setLong(1, bucket));
        }
        return new Receipt(false, accepted);
    }

    @Scheduled(fixedDelay = 5000)
    @Transactional
    void checkHost() {
        HostState host = lockHost();
        Instant now = Instant.now();
        boolean changed = expireOffline(host, now);
        if (host.cooldownReceivedAt != null && elapsed(host.cooldownReceivedAt, now, COOLDOWN_SECONDS)) {
            close(host, host.cooldownAt, "NORMAL_EXIT");
            changed = true;
        }
        if (changed) {
            saveHost(host);
        }
    }

    private boolean expireOffline(HostState host, Instant now) {
        if (host.lastSeenAt == null) {
            return false;
        }
        boolean changed = false;
        if ("ONLINE".equals(host.status) && now.isAfter(host.lastSeenAt.plusSeconds(20))) {
            host.status = "OFFLINE";
            changed = true;
        }
        if (host.session != null && now.isAfter(host.lastSeenAt.plusSeconds(60))) {
            close(host, host.lastSeenAt, "HOST_OFFLINE_TIMEOUT");
            changed = true;
        }
        return changed;
    }

    private Long advance(HostState host, TrackedGame game, long driverId, Instant time, Instant receivedAt) {
        if (game != null && game.ignored()) {
            game = null;
        }
        var running = host.session;
        if (running != null && host.cooldownAt != null && elapsed(host.cooldownAt, time, COOLDOWN_SECONDS)) {
            close(host, host.cooldownAt, "NORMAL_EXIT");
            running = null;
        }
        if (game == null) {
            if (running != null && host.cooldownAt == null) {
                host.cooldownAt = time;
                host.cooldownReceivedAt = receivedAt;
                jdbc.update("UPDATE game_sessions SET status = 'COOLDOWN' WHERE id = ?", running.id());
            }
            return null;
        }
        if (running != null && (running.gameId() != game.id() || running.driverId() != driverId)) {
            Instant end = host.cooldownAt == null ? time : host.cooldownAt;
            close(host, end, running.driverId() != driverId ? "DRIVER_CHANGED" : "GAME_CHANGED");
            running = null;
        }
        if (running == null) {
            long id = jdbc.queryForObject("""
                    INSERT INTO game_sessions (game_id, driver_version_id, status, started_at)
                    VALUES (?, ?, 'WARMUP', ?) RETURNING id
                    """, Long.class, game.id(), driverId, timestamp(time));
            running = new RunningSession(id, game.id(), driverId, time, null);
            host.session = running;
        } else {
            Instant activeAt = running.activeAt();
            if (activeAt == null && elapsed(running.startedAt(), time, WARMUP_SECONDS)) {
                activeAt = running.startedAt().plusSeconds(WARMUP_SECONDS);
            }
            if (host.cooldownAt != null || !java.util.Objects.equals(activeAt, running.activeAt())) {
                jdbc.update("UPDATE game_sessions SET status = ?, active_at = ? WHERE id = ?",
                        activeAt == null ? "WARMUP" : "ACTIVE", nullableTimestamp(activeAt), running.id());
                host.session = new RunningSession(running.id(), running.gameId(), running.driverId(),
                        running.startedAt(), activeAt);
            }
        }
        host.cooldownAt = null;
        host.cooldownReceivedAt = null;
        return running.id();
    }

    static boolean elapsed(Instant from, Instant to, long seconds) {
        return !to.isBefore(from.plusSeconds(seconds));
    }

    private void close(HostState host, Instant time, String reason) {
        var session = host.session;
        reports.finalizeSession(session.id(), session.startedAt(), session.activeAt(), time, reason);
        host.session = null;
        host.cooldownAt = null;
        host.cooldownReceivedAt = null;
    }

    private long driver(TelemetryBatch.Driver driver, Instant now) {
        var result = jdbc.queryForList("""
                SELECT id FROM driver_versions WHERE adrenalin_ver = ? AND driver_build = ?
                """, Long.class, driver.adrenalinVer(), driver.driverBuild());
        if (!result.isEmpty()) {
            return result.getFirst();
        }
        return jdbc.queryForObject("""
                INSERT INTO driver_versions (adrenalin_ver, driver_build, detected_at)
                VALUES (?, ?, ?) RETURNING id
                """, Long.class, driver.adrenalinVer(), driver.driverBuild(), timestamp(now));
    }

    private TrackedGame game(TelemetryBatch.Game game) {
        var existing = jdbc.query("""
                SELECT id, ignore_tracking FROM games WHERE lower(executable_name) = lower(?)
                """, (row, index) -> new TrackedGame(row.getLong(1), row.getBoolean(2)), game.executableName());
        if (!existing.isEmpty()) {
            return existing.getFirst();
        }
        long id = jdbc.queryForObject("""
                INSERT INTO games (title, executable_name, install_path) VALUES (?, ?, ?) RETURNING id
                """, Long.class, game.title(), game.executableName(), game.installPath());
        return new TrackedGame(id, false);
    }

    private Long historicalSession(TelemetryBatch.Sample sample, long driverId) {
        if (sample.game() == null) {
            return null;
        }
        var at = timestamp(sample.recordedAt());
        return jdbc.queryForList("""
                SELECT s.id FROM game_sessions s JOIN games g ON g.id = s.game_id
                WHERE lower(g.executable_name) = lower(?) AND s.driver_version_id = ? AND s.started_at <= ?
                  AND s.ended_at IS NULL
                ORDER BY s.started_at DESC, s.id DESC LIMIT 1
                """, Long.class, sample.game().executableName(), driverId, at).stream().findFirst().orElse(null);
    }

    private int insertSample(TelemetryBatch.Sample sample, long driverId, Long sessionId, boolean gaming) {
        return jdbc.update("""
                INSERT INTO telemetry_samples (
                    recorded_at, session_id, driver_id, tracking_game, current_fps, frametime_p99_ms,
                    cpu_temp_c, cpu_util_pct, cpu_max_core_util_pct, cpu_boost_clock_mhz, cpu_package_power_w,
                    gpu_temp_c, gpu_hotspot_c, gpu_util_pct, gpu_vram_used_mb, gpu_vram_total_mb,
                    gpu_core_clock_mhz, gpu_mem_clock_mhz, gpu_board_power_w, gpu_fan_rpm, ram_used_mb,
                    ram_total_mb, top_processes, frame_times_ms, game
                )
                SELECT ?, ?, ?, ?, t.current_fps, t.frametime_p99_ms,
                    t.cpu_temp_tctl_c, t.cpu_util_pct, t.cpu_max_core_util_pct, t.cpu_boost_clock_mhz,
                    t.cpu_package_power_w, t.gpu_temp_edge_c, t.gpu_temp_hotspot_c, t.gpu_util_pct,
                    t.gpu_vram_used_mb, t.gpu_vram_total_mb, t.gpu_core_clock_mhz, t.gpu_mem_clock_mhz,
                    t.gpu_board_power_w, t.gpu_fan_rpm, t.ram_used_mb, t.ram_total_mb,
                    t."topProcesses", coalesce(t."frameTimesMs", '[]'::jsonb), t.game
                FROM jsonb_to_record(CAST(? AS jsonb)) AS t (
                    current_fps double precision, frametime_p99_ms double precision,
                    cpu_temp_tctl_c double precision, cpu_util_pct double precision,
                    cpu_max_core_util_pct double precision, cpu_boost_clock_mhz double precision,
                    cpu_package_power_w double precision, gpu_temp_edge_c double precision,
                    gpu_temp_hotspot_c double precision, gpu_util_pct double precision,
                    gpu_vram_used_mb double precision, gpu_vram_total_mb double precision,
                    gpu_core_clock_mhz double precision, gpu_mem_clock_mhz double precision,
                    gpu_board_power_w double precision, gpu_fan_rpm double precision,
                    ram_used_mb double precision, ram_total_mb double precision,
                    "topProcesses" jsonb, "frameTimesMs" jsonb, game jsonb
                ) ON CONFLICT (recorded_at) DO NOTHING
                """, timestamp(sample.recordedAt()), sessionId, driverId, gaming, sample.data().toString());
    }

    private HostState lockHost() {
        var state = jdbc.queryForObject("""
                SELECT status, last_seen_at, last_recorded_at, driver_id, last_snapshot::text,
                       cooldown_at, cooldown_received_at, current_session_id
                FROM host_status WHERE host_id = ? FOR UPDATE
                """, (row, index) -> {
                    var host = new HostState();
                    host.status = row.getString(1);
                    host.lastSeenAt = SqlRows.instant(row, 2);
                    host.lastRecordedAt = SqlRows.instant(row, 3);
                    host.driverId = row.getObject(4, Long.class);
                    host.lastSnapshot = row.getString(5);
                    host.cooldownAt = SqlRows.instant(row, 6);
                    host.cooldownReceivedAt = SqlRows.instant(row, 7);
                    return new LockedHost(host, row.getObject(8, Long.class));
                }, HOST);
        var host = state.host();
        if (state.sessionId() != null) {
            host.session = jdbc.queryForObject("""
                    SELECT id, game_id, driver_version_id, started_at, active_at FROM game_sessions WHERE id = ?
                    """, (row, index) -> new RunningSession(row.getLong(1), row.getLong(2), row.getLong(3),
                    SqlRows.instant(row, 4), SqlRows.instant(row, 5)), state.sessionId());
        }
        return host;
    }

    private void saveHost(HostState host) {
        jdbc.update("""
                UPDATE host_status SET status = ?, last_seen_at = ?, last_recorded_at = ?, driver_id = ?,
                    last_snapshot = CAST(? AS jsonb), cooldown_at = ?, cooldown_received_at = ?,
                    current_session_id = ? WHERE host_id = ?
                """, host.status, nullableTimestamp(host.lastSeenAt), nullableTimestamp(host.lastRecordedAt),
                host.driverId, host.lastSnapshot, nullableTimestamp(host.cooldownAt),
                nullableTimestamp(host.cooldownReceivedAt), host.session == null ? null : host.session.id(), HOST);
    }

    private static java.time.OffsetDateTime nullableTimestamp(Instant time) {
        return time == null ? null : timestamp(time);
    }

    private static final class HostState {
        String status;
        Instant lastSeenAt;
        Instant lastRecordedAt;
        Long driverId;
        String lastSnapshot;
        RunningSession session;
        Instant cooldownAt;
        Instant cooldownReceivedAt;
    }

    private record TrackedGame(long id, boolean ignored) {}

    private record RunningSession(long id, long gameId, long driverId, Instant startedAt, Instant activeAt) {}

    private record LockedHost(HostState host, Long sessionId) {}
}
