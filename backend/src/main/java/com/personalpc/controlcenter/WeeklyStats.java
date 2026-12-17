package com.personalpc.controlcenter;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class WeeklyStats {
    private final NamedParameterJdbcTemplate db;

    WeeklyStats(JdbcTemplate jdbc) { db = new NamedParameterJdbcTemplate(jdbc); }

    record Week(String start, int sessions, long seconds, Double avgFps, Double fps1PercentLow) {}

    @GetMapping("/api/v1/stats/weekly")
    List<Week> weekly(@RequestParam(defaultValue = "UTC") String zone,
                      @RequestParam(required = false) Long gameId,
                      @RequestParam(required = false) Long driverId) {
        ZoneId tz;
        try { tz = ZoneId.of(zone); }
        catch (DateTimeException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid time zone"); }
        LocalDate start = LocalDate.now(tz).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(7);
        var params = new MapSqlParameterSource().addValue("game", gameId, java.sql.Types.BIGINT)
                .addValue("driver", driverId, java.sql.Types.BIGINT);
        var intervals = new ArrayList<String>();
        // Bind local calendar boundaries as instants, including weeks spanning DST changes.
        for (int i = 0; i <= 8; i++) {
            params.addValue("t" + i, start.plusWeeks(i).atStartOfDay(tz).toOffsetDateTime());
            if (i > 0) intervals.add("(" + (i - 1) + ",:t" + (i - 1) + ",:t" + i + ")");
        }
        return db.query("""
                WITH weeks(n,lo,hi) AS (VALUES %s), spans AS (
                    SELECT n, s.id, s.avg_fps, s.fps_1_percent_low,
                           CASE WHEN s.id IS NOT NULL THEN extract(epoch FROM
                               least(s.ended_at,hi) - greatest(s.started_at,lo)) END AS seconds
                    FROM weeks LEFT JOIN game_sessions s ON s.status='COMPLETED'
                        AND s.started_at < hi AND s.ended_at > lo
                        AND (:game IS NULL OR s.game_id=:game)
                        AND (:driver IS NULL OR s.driver_version_id=:driver)
                )
                SELECT n,count(id),coalesce(round(sum(seconds)),0),
                    sum(avg_fps*seconds)/nullif(sum(seconds) FILTER(WHERE avg_fps IS NOT NULL),0),
                    sum(fps_1_percent_low*seconds)/nullif(sum(seconds) FILTER(WHERE fps_1_percent_low IS NOT NULL),0)
                FROM spans GROUP BY n ORDER BY n
                """.formatted(String.join(",", intervals)), params, (row, index) -> new Week(
                start.plusWeeks(row.getInt(1)).toString(), row.getInt(2), row.getLong(3),
                row.getObject(4, Double.class), row.getObject(5, Double.class)));
    }
}
