package com.personalpc.controlcenter;

import java.time.Instant;
import java.time.ZoneId;
import java.time.DateTimeException;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.temporal.ChronoUnit;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class EnergyController {
    private final JdbcTemplate jdbc;

    EnergyController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Energy(double seconds, double cpuWh, double gpuWh) {}

    record Period(String day, double seconds, double cpuWh, double gpuWh) {}

    @Scheduled(fixedDelay = 60000)
    void summarize() {
        // Lock before calculating so a concurrently arriving batch can invalidate the result.
        jdbc.update("""
                WITH pending AS MATERIALIZED (
                    SELECT bucket FROM energy_totals WHERE seconds IS NULL
                        AND bucket < time_bucket('15 minutes', now()) ORDER BY bucket LIMIT 128 FOR UPDATE
                )
                UPDATE energy_totals t SET seconds=e.seconds, cpu_wh=e.cpu_wh, gpu_wh=e.gpu_wh
                FROM pending p CROSS JOIN LATERAL bucket_energy(p.bucket) e WHERE t.bucket=p.bucket
                """);
    }

    // Invalidated and current buckets must be calculated in the same snapshot as cached ones.
    private static final String TOTALS = """
            totals AS (
                SELECT bucket, seconds, cpu_wh, gpu_wh FROM energy_totals WHERE seconds IS NOT NULL
                UNION ALL
                SELECT bucket, e.seconds, e.cpu_wh, e.gpu_wh FROM energy_totals t
                    CROSS JOIN LATERAL bucket_energy(t.bucket) e WHERE t.seconds IS NULL
            )
            """;

    @GetMapping("/api/v1/energy/daily")
    List<Period> daily(@RequestParam String zone) {
        ZoneId tz;
        try { tz = ZoneId.of(zone); }
        catch (DateTimeException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
        var today = java.time.LocalDate.now(tz);
        return jdbc.query("WITH " + TOTALS + """
                SELECT * FROM totals WHERE bucket >= ? AND bucket <= now()
                ORDER BY bucket
                """, rs -> {
            var days = new java.util.TreeMap<String, Period>();
            while (rs.next()) {
                String day = rs.getTimestamp(1).toInstant().atZone(tz).toLocalDate().toString();
                days.merge(day, new Period(day, rs.getDouble(2), rs.getDouble(3), rs.getDouble(4)),
                        (a,b) -> new Period(day, a.seconds + b.seconds, a.cpuWh + b.cpuWh, a.gpuWh + b.gpuWh));
            }
            return List.copyOf(days.values());
        }, SqlRows.timestamp(today.minusDays(31).atStartOfDay(tz).toInstant()));
    }

    // Only integrate consecutive, valid sensor readings. Never extend the last
    // known load over a shutdown, collector outage or a missing sensor reading.
    @GetMapping("/api/v1/energy")
    Energy energy(@RequestParam(required = false) Instant since,
                  @RequestParam(required = false) Long sessionId) {
        Instant now = Instant.now();
        if ((since == null) == (sessionId == null) ||
                (since != null && since.isBefore(now.minus(26, ChronoUnit.HOURS)))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pass local midnight or a session ID");
        }
        if (sessionId != null) {
            return jdbc.queryForObject(RAW.formatted("session_id = ?"), EnergyController::map,
                    sessionId, SqlRows.timestamp(now));
        }
        if (since.isAfter(now)) return new Energy(0, 0, 0);

        // The first bucket may be partial. Leave at least two seconds before the
        // cut so no interval in a cached bucket can start before 'since'.
        long cut = (Math.floorDiv(since.getEpochSecond() + 2, 900) + 1) * 900;
        var boundary = SqlRows.timestamp(Instant.ofEpochSecond(cut));
        return jdbc.queryForObject("WITH " + TOTALS + ", partial AS (" +
                RAW.formatted("recorded_at >= ? AND recorded_at < ?") + """
                )
                SELECT sum(seconds), sum(cpu_wh), sum(gpu_wh) FROM (
                    SELECT * FROM partial
                    UNION ALL
                    SELECT seconds, cpu_wh, gpu_wh FROM totals WHERE bucket >= ? AND bucket <= now()
                ) combined
                """, EnergyController::map, SqlRows.timestamp(since), boundary, SqlRows.timestamp(now), boundary);
    }

    private static Energy map(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Energy(row.getDouble(1), row.getDouble(2), row.getDouble(3));
    }

    private static final String RAW = """
                WITH intervals AS (
                    SELECT extract(epoch FROM recorded_at - lag(recorded_at) OVER w) AS dt,
                        cpu_package_power_w AS cpu, lag(cpu_package_power_w) OVER w AS prev_cpu,
                        gpu_board_power_w AS gpu, lag(gpu_board_power_w) OVER w AS prev_gpu
                    FROM telemetry_samples WHERE %s AND recorded_at <= ?
                    WINDOW w AS (ORDER BY recorded_at)
                )
                SELECT coalesce(sum(dt), 0) AS seconds,
                       coalesce(sum((cpu + prev_cpu) * dt / 7200), 0) AS cpu_wh,
                       coalesce(sum((gpu + prev_gpu) * dt / 7200), 0) AS gpu_wh
                FROM intervals WHERE dt > 0 AND dt <= 2
                    AND cpu >= 0 AND gpu >= 0 AND prev_cpu >= 0 AND prev_gpu >= 0
                """;
}
