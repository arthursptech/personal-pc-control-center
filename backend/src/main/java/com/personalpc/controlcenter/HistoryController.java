package com.personalpc.controlcenter;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
class HistoryController {
    private static final String SESSION = """
            SELECT s.*, g.title AS game_title, g.cover_image, d.adrenalin_ver, d.driver_build
            FROM game_sessions s
            JOIN games g ON g.id = s.game_id
            JOIN driver_versions d ON d.id = s.driver_version_id
            """;

    private final JdbcTemplate jdbc;
    private final SqlRows rows;

    HistoryController(JdbcTemplate jdbc, SqlRows rows) {
        this.jdbc = jdbc;
        this.rows = rows;
    }

    @GetMapping("/games")
    List<Map<String, Object>> games(@RequestParam(defaultValue = "false") boolean artwork) {
        String image = artwork ? ", cover_image" : "";
        return jdbc.query("SELECT id, title, executable_name, ignore_tracking, "
                + "auto_cover AND cover_image IS NULL AS needs_cover" + image + " FROM games ORDER BY title, id", rows);
    }

    @GetMapping("/sessions")
    List<Map<String, Object>> sessions(@RequestParam(required = false) Long gameId,
                                      @RequestParam(required = false) Long driverId,
                                      @RequestParam(defaultValue = "0") int page,
                                      @RequestParam(defaultValue = "50") int size) {
        if (page < 0 || size < 1 || size > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page or size");
        }
        var parameters = new MapSqlParameterSource()
                .addValue("gameId", gameId, java.sql.Types.BIGINT)
                .addValue("driverId", driverId, java.sql.Types.BIGINT)
                .addValue("size", size)
                .addValue("offset", (long) page * size);
        return new NamedParameterJdbcTemplate(jdbc).query(SESSION + """
                WHERE s.status = 'COMPLETED' AND (:gameId IS NULL OR s.game_id = :gameId)
                  AND (:driverId IS NULL OR s.driver_version_id = :driverId)
                ORDER BY s.started_at DESC, s.id DESC
                LIMIT :size OFFSET :offset
                """, parameters, rows);
    }

    @GetMapping("/sessions/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Map<String, Object> session(@PathVariable long id) {
        var session = jdbc.query(SESSION + "WHERE s.id = ?", rows, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Session not found"));
        session.put("records", jdbc.queryForObject("""
                SELECT max(avg_fps) AS avg_fps, max(fps_1_percent_low) AS fps_1_percent_low,
                       max(fps_per_watt) AS fps_per_watt, count(*) AS sessions
                FROM game_sessions WHERE game_id = ? AND status='COMPLETED' AND avg_fps > 0
                """, rows, session.get("gameId")));
        session.put("timeline", jdbc.query(
                """
                SELECT recorded_at, current_fps, frametime_p99_ms, cpu_max_core_util_pct, cpu_temp_c, cpu_util_pct,
                       gpu_temp_c, gpu_hotspot_c, gpu_util_pct, gpu_vram_used_mb, ram_used_mb,
                       cpu_boost_clock_mhz AS cpu_clock_mhz, cpu_package_power_w AS cpu_power_w,
                       gpu_core_clock_mhz AS gpu_clock_mhz, gpu_board_power_w AS gpu_power_w
                FROM telemetry_samples WHERE session_id = ? ORDER BY recorded_at
                """, rows, id));
        session.put("anomalies", jdbc.query(
                "SELECT *, anomaly_type AS type FROM process_anomalies WHERE session_id = ? ORDER BY detected_at, id", rows, id));
        session.put("previous", jdbc.query(SESSION + """
                JOIN game_sessions current_session ON current_session.id = ?
                WHERE s.game_id = current_session.game_id
                  AND (s.started_at, s.id) < (current_session.started_at, current_session.id)
                  AND s.status = 'COMPLETED'
                ORDER BY s.started_at DESC, s.id DESC
                LIMIT 1
                """, rows, id).stream().findFirst().orElse(null));
        return session;
    }

    @GetMapping("/drivers")
    List<Map<String, Object>> drivers() {
        return jdbc.query("SELECT * FROM driver_versions ORDER BY detected_at DESC, id DESC", rows);
    }

    @GetMapping("/drivers/comparison")
    List<Map<String, Object>> comparison(@RequestParam long gameId) {
        return jdbc.query("""
                SELECT d.id AS driver_id, d.adrenalin_ver, d.driver_build, d.detected_at,
                       AVG(s.avg_fps) AS avg_fps, AVG(s.fps_1_percent_low) AS fps_1_percent_low,
                       MAX(s.peak_gpu_temp_c) AS peak_gpu_temp_c, MAX(s.peak_cpu_temp_c) AS peak_cpu_temp_c,
                       COUNT(*) AS session_count
                FROM driver_versions d
                JOIN game_sessions s ON s.driver_version_id = d.id
                WHERE s.game_id = ? AND s.status = 'COMPLETED'
                GROUP BY d.id
                ORDER BY d.detected_at DESC, d.id DESC
                """, rows, gameId);
    }

    @GetMapping("/anomalies")
    List<Map<String, Object>> anomalies() {
        return jdbc.query("""
                SELECT a.*, a.anomaly_type AS type, g.title AS game_title
                FROM process_anomalies a LEFT JOIN game_sessions s ON s.id = a.session_id
                LEFT JOIN games g ON g.id = s.game_id
                ORDER BY a.detected_at DESC, a.id DESC
                """, rows);
    }

    @PatchMapping("/anomalies/{id}/ack")
    Map<String, Object> acknowledge(@PathVariable long id) {
        return jdbc.query("""
                UPDATE process_anomalies SET acknowledged = true, acknowledged_at = COALESCE(acknowledged_at, now())
                WHERE id = ? RETURNING *, anomaly_type AS type
                """, rows, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Anomaly not found"));
    }
}
