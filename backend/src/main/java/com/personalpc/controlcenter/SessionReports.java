package com.personalpc.controlcenter;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class SessionReports {
    private static final long MIN_SESSION_SECONDS = 300;
    private static final double REGRESSION_THRESHOLD_PCT = -10;
    private final JdbcTemplate jdbc;
    private final SqlRows rows;
    private final Anomalies anomalies;
    private final Notifications notifications;

    SessionReports(JdbcTemplate jdbc, SqlRows rows, Anomalies anomalies, Notifications notifications) {
        this.jdbc = jdbc;
        this.rows = rows;
        this.anomalies = anomalies;
        this.notifications = notifications;
    }

    void finalizeSession(long id, Instant startedAt, Instant activeAt, Instant endedAt, String reason) {
        if (endedAt.isBefore(startedAt)) {
            endedAt = startedAt;
        }
        long duration = Duration.between(startedAt, endedAt).toSeconds();
        boolean completed = activeAt != null && duration >= MIN_SESSION_SECONDS;
        jdbc.update("""
                UPDATE game_sessions SET ended_at = ?, close_reason = ?, duration_seconds = ?, status = ?
                WHERE id = ?
                """, SqlRows.timestamp(endedAt), reason, duration, completed ? "COMPLETED" : "DISCARDED", id);
        if (!completed) {
            updateAnomalyCount(id);
            return;
        }
        aggregate(id, activeAt, endedAt);
        jdbc.queryForObject("SELECT analyze_game(?)", Long.class, id);
        var current = jdbc.queryForObject("""
                SELECT id, driver_version_id, avg_fps, fps_1_percent_low FROM game_sessions WHERE id = ?
                """, SessionReports::performance, id);
        var baselines = jdbc.query("""
                SELECT s.id, s.driver_version_id, s.avg_fps, s.fps_1_percent_low
                FROM game_sessions s JOIN game_sessions current_session ON current_session.id = ?
                WHERE s.game_id = current_session.game_id AND s.status = 'COMPLETED'
                  AND (s.started_at, s.id) < (current_session.started_at, current_session.id)
                ORDER BY s.started_at DESC, s.id DESC LIMIT 5
                """, SessionReports::performance, id);
        Double previousDelta = baselines.isEmpty() ? null : delta(current, baselines.getFirst());
        Double avg5Delta = baselines.isEmpty() ? null : delta(current, average(baselines));
        jdbc.update("UPDATE game_sessions SET perf_delta_vs_prev = ?, perf_delta_vs_avg5 = ? WHERE id = ?",
                previousDelta, avg5Delta, id);
        if (previousDelta != null && previousDelta <= REGRESSION_THRESHOLD_PCT
                && current.driverId() != baselines.getFirst().driverId()) {
            anomalies.record("DRIVER_REGRESSION", "WARNING", endedAt, id, null,
                    "Performance declined compared with the previous driver",
                    java.util.Map.of("previousSessionId", baselines.getFirst().id(), "deltaPct", previousDelta),
                    false);
        }
        updateAnomalyCount(id);
        var session = jdbc.queryForObject("""
                SELECT s.*, g.title AS game_title, d.adrenalin_ver
                FROM game_sessions s JOIN games g ON g.id = s.game_id
                JOIN driver_versions d ON d.id = s.driver_version_id WHERE s.id = ?
                """, rows, id);
        var report = new LinkedHashMap<String, Object>();
        report.put("gameTitle", session.get("gameTitle"));
        report.put("sessionId", id);
        report.put("playtimeFormatted", "%dh %02dmin".formatted(duration / 3600, duration / 60 % 60));
        report.put("durationSeconds", duration);
        report.put("averageFps", current.avgFps());
        report.put("onePercentLowFps", current.lowFps());
        report.put("peakGpuTempC", session.get("peakGpuTempC"));
        report.put("peakCpuTempC", session.get("peakCpuTempC"));
        var vram = (Number) session.get("peakVramUsedMb");
        report.put("peakVramGb", vram == null ? null : vram.doubleValue() / 1024);
        report.put("driverVersion", session.get("adrenalinVer"));
        report.put("performanceDeltaPct", previousDelta);
        report.put("comparisonBaseline", baselines.isEmpty() ? null : "PREVIOUS_SESSION");
        report.put("anomaliesDuringSession", session.get("anomalyCount"));
        jdbc.update("UPDATE game_sessions SET report_summary_json = CAST(? AS jsonb) WHERE id = ?",
                rows.json(report), id);
        notifications.enqueue("Game session report", report);
    }

    private void updateAnomalyCount(long id) {
        jdbc.update("""
                UPDATE game_sessions s SET anomaly_count = (SELECT count(*) FROM process_anomalies a WHERE a.session_id = s.id)
                WHERE s.id = ?
                """, id);
    }

    private void aggregate(long id, Instant activeAt, Instant endedAt) {
        jdbc.update("""
                WITH samples AS MATERIALIZED (
                    SELECT * FROM telemetry_samples
                    WHERE session_id = ? AND recorded_at BETWEEN ? AND ?
                ), sensor_stats AS (
                    SELECT avg(current_fps) FILTER (WHERE current_fps > 0) AS avg_fps,
                           avg(cpu_temp_c) AS avg_cpu_temp, max(cpu_temp_c) AS peak_cpu_temp,
                           avg(gpu_temp_c) AS avg_gpu_temp, max(gpu_temp_c) AS peak_gpu_temp,
                           avg(gpu_hotspot_c) AS avg_gpu_hotspot, max(gpu_hotspot_c) AS peak_gpu_hotspot,
                           max(ram_used_mb) AS peak_ram, max(gpu_vram_used_mb) AS peak_vram,
                           avg(cpu_util_pct) AS avg_cpu_util, avg(gpu_util_pct) AS avg_gpu_util
                    FROM samples
                ), frames AS (
                    SELECT frame.value::double precision AS ms
                    FROM samples CROSS JOIN LATERAL jsonb_array_elements_text(frame_times_ms) AS frame(value)
                ), ranked_frames AS (
                    SELECT ms, row_number() OVER (ORDER BY ms DESC) AS ranking, count(*) OVER () AS frame_count
                    FROM frames
                ), frame_stats AS (
                    SELECT 1000.0 / NULLIF(avg(ms), 0) AS avg_fps,
                           1000.0 / NULLIF(avg(ms) FILTER (WHERE ranking <= ceil(frame_count * 0.01)), 0) AS low_1,
                           1000.0 / NULLIF(avg(ms) FILTER (WHERE ranking <= ceil(frame_count * 0.001)), 0) AS low_01,
                           stddev_pop(ms) AS std_ms
                    FROM ranked_frames
                )
                UPDATE game_sessions SET avg_fps = coalesce(frame_stats.avg_fps, sensor_stats.avg_fps),
                    fps_1_percent_low = low_1, fps_0_1_percent_low = low_01, frame_time_std_ms = std_ms,
                    avg_cpu_temp_c = avg_cpu_temp, peak_cpu_temp_c = peak_cpu_temp,
                    avg_gpu_temp_c = avg_gpu_temp, peak_gpu_temp_c = peak_gpu_temp,
                    avg_gpu_hotspot_c = avg_gpu_hotspot, peak_gpu_hotspot_c = peak_gpu_hotspot,
                    peak_ram_used_mb = peak_ram, peak_vram_used_mb = peak_vram,
                    avg_cpu_util_pct = avg_cpu_util, avg_gpu_util_pct = avg_gpu_util
                FROM sensor_stats CROSS JOIN frame_stats WHERE game_sessions.id = ?
                """, id, SqlRows.timestamp(activeAt), SqlRows.timestamp(endedAt), id);
    }

    record Performance(long id, long driverId, Double avgFps, Double lowFps) {}

    private static Performance performance(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Performance(row.getLong(1), row.getLong(2), row.getObject(3, Double.class),
                row.getObject(4, Double.class));
    }

    private static Performance average(List<Performance> sessions) {
        var fps = sessions.stream().map(Performance::avgFps).filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue).average();
        var low = sessions.stream().map(Performance::lowFps).filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue).average();
        return new Performance(0, 0, fps.isPresent() ? fps.getAsDouble() : null,
                low.isPresent() ? low.getAsDouble() : null);
    }

    static Double delta(Performance current, Performance baseline) {
        Double fps = change(current.avgFps(), baseline.avgFps());
        Double low = change(current.lowFps(), baseline.lowFps());
        return fps == null ? low : low == null ? fps : 0.65 * fps + 0.35 * low;
    }

    private static Double change(Double current, Double baseline) {
        return current == null || baseline == null || baseline <= 0 ? null : (current / baseline - 1) * 100;
    }
}
