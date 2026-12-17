package com.personalpc.controlcenter;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class HealthController {
    private final JdbcTemplate jdbc;
    private final SqlRows rows;

    HealthController(JdbcTemplate jdbc, SqlRows rows) {
        this.jdbc = jdbc;
        this.rows = rows;
    }

    @GetMapping("/api/v1/health/hardware")
    Map<String, Object> health(@RequestParam(defaultValue="24") int hours) {
        String interval = switch (hours) {
            case 24 -> "10 minutes";
            case 168 -> "1 hour";
            case 720 -> "6 hours";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
        var scan = jdbc.query("SELECT recorded_at,report FROM hardware_health", rows);
        var trends = jdbc.query("""
                SELECT time_bucket(CAST(? AS interval),recorded_at) AS recorded_at,
                       max(cpu_temp_c) AS cpu, max(gpu_temp_c) AS gpu, max(gpu_hotspot_c) AS hotspot,
                       avg(cpu_temp_c) AS cpu_avg, avg(gpu_temp_c) AS gpu_avg, avg(gpu_hotspot_c) AS hotspot_avg
                FROM telemetry_samples WHERE recorded_at BETWEEN now() - make_interval(hours => ?) AND now()
                GROUP BY 1 ORDER BY 1
                """, rows, interval, hours);
        var throttling = jdbc.query("""
                SELECT anomaly_type,detected_at,message,details FROM process_anomalies
                WHERE anomaly_type IN ('CPU_THROTTLE','GPU_THROTTLE')
                    AND detected_at BETWEEN now() - make_interval(hours => ?) AND now()
                ORDER BY detected_at DESC LIMIT 50
                """, rows, hours);
        return Map.of("scan", scan.isEmpty() ? Map.of() : scan.getFirst(), "trends", trends, "throttling", throttling);
    }
}
