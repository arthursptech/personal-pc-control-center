ALTER TABLE game_sessions
    ADD COLUMN fps_per_watt double precision,
    ADD COLUMN gpu_bound_pct double precision,
    ADD COLUMN cpu_bound_pct double precision,
    ADD COLUMN frame_count bigint,
    ADD COLUMN stutter_frames bigint,
    ADD COLUMN worst_frame_ms double precision,
    ADD COLUMN worst_frame_at timestamptz;

-- Retain the analysis after the individual frames expire. Match FPS and power
-- on the same samples. A busy GPU takes precedence over a simultaneous busy core.
CREATE FUNCTION analyze_game(target bigint) RETURNS bigint LANGUAGE sql AS $$
    WITH samples AS MATERIALIZED (
        SELECT t.recorded_at, t.current_fps, t.cpu_package_power_w, t.gpu_board_power_w,
               t.gpu_util_pct, t.cpu_max_core_util_pct, t.frame_times_ms
        FROM telemetry_samples t JOIN game_sessions s ON s.id=t.session_id
        WHERE s.id=target AND t.recorded_at BETWEEN s.active_at AND s.ended_at
    ), load AS (
        SELECT sum(current_fps) FILTER (WHERE powered) /
                   nullif(sum(cpu_package_power_w + gpu_board_power_w) FILTER (WHERE powered),0) AS efficiency,
               100 * avg((gpu_util_pct >= 95)::int) FILTER (WHERE measured) AS gpu,
               100 * avg((gpu_util_pct < 90 AND cpu_max_core_util_pct >= 90)::int) FILTER (WHERE measured) AS cpu
        FROM (SELECT *, cpu_package_power_w > 0 AND gpu_board_power_w > 0 AS powered,
                     gpu_util_pct BETWEEN 0 AND 100 AND cpu_max_core_util_pct BETWEEN 0 AND 100 AS measured
              FROM samples WHERE current_fps > 0) valid
    ), pacing AS (
        SELECT recorded_at, f.* FROM samples CROSS JOIN LATERAL (
            WITH frames AS MATERIALIZED (
                SELECT value::float8 AS ms FROM jsonb_array_elements_text(frame_times_ms) WHERE value::float8 > 0
            )
            SELECT count(*) AS n, max(ms) AS worst,
                   count(*) FILTER (WHERE ms > 1000.0/30 AND ms > 2 * (
                       SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY ms) FROM frames)) AS spikes
            FROM frames
        ) f WHERE f.n > 0
    ), summary AS (
        SELECT sum(n) AS frames, sum(spikes) AS spikes, max(worst) AS worst,
               (array_agg(recorded_at ORDER BY worst DESC, recorded_at))[1] AS worst_at FROM pacing
    )
    UPDATE game_sessions SET fps_per_watt=load.efficiency, gpu_bound_pct=load.gpu, cpu_bound_pct=load.cpu,
        frame_count=summary.frames, stutter_frames=summary.spikes,
        worst_frame_ms=summary.worst, worst_frame_at=summary.worst_at
    FROM load, summary WHERE id=target RETURNING id
$$;

SELECT analyze_game(id) FROM game_sessions WHERE status='COMPLETED'
    AND EXISTS (SELECT 1 FROM telemetry_samples WHERE session_id=game_sessions.id);
