-- Quarter-hour boundaries align with modern local midnights, including fractional UTC offsets.
CREATE TABLE energy_totals (
    bucket timestamptz PRIMARY KEY,
    seconds double precision,
    cpu_wh double precision,
    gpu_wh double precision
);

INSERT INTO energy_totals(bucket)
SELECT DISTINCT time_bucket('15 minutes', recorded_at) FROM telemetry_samples;

-- Assign intervals by end time. Read two extra seconds to bridge adjacent buckets.
CREATE FUNCTION bucket_energy(b timestamptz)
RETURNS TABLE(seconds double precision, cpu_wh double precision, gpu_wh double precision)
LANGUAGE sql STABLE AS $$
    WITH samples AS (
        SELECT recorded_at, extract(epoch FROM recorded_at - lag(recorded_at) OVER w)::float8 AS dt,
               cpu_package_power_w AS cpu, lag(cpu_package_power_w) OVER w AS prev_cpu,
               gpu_board_power_w AS gpu, lag(gpu_board_power_w) OVER w AS prev_gpu
        FROM telemetry_samples
        WHERE recorded_at >= b - interval '2 seconds' AND recorded_at < b + interval '15 minutes'
            AND recorded_at <= now()
        WINDOW w AS (ORDER BY recorded_at)
    )
    SELECT coalesce(sum(dt),0), coalesce(sum((cpu+prev_cpu)*dt/7200),0), coalesce(sum((gpu+prev_gpu)*dt/7200),0)
    FROM samples WHERE recorded_at >= b AND dt > 0 AND dt <= 2
        AND cpu >= 0 AND prev_cpu >= 0 AND gpu >= 0 AND prev_gpu >= 0
$$;
