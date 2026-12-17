CREATE EXTENSION IF NOT EXISTS timescaledb;

CREATE TABLE games (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title text NOT NULL,
    executable_name text NOT NULL,
    install_path text,
    created_at timestamptz NOT NULL DEFAULT now(),
    auto_discovered boolean NOT NULL DEFAULT true,
    ignore_tracking boolean NOT NULL DEFAULT false
);
CREATE UNIQUE INDEX games_executable_name_unique ON games (lower(executable_name));

CREATE TABLE driver_versions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    adrenalin_ver text NOT NULL,
    driver_build text NOT NULL,
    gpu_model text NOT NULL DEFAULT 'AMD Radeon RX 9060 XT',
    detected_at timestamptz NOT NULL,
    UNIQUE (adrenalin_ver, driver_build)
);

CREATE TABLE game_sessions (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    game_id bigint NOT NULL REFERENCES games (id),
    driver_version_id bigint NOT NULL REFERENCES driver_versions (id),
    status text NOT NULL CHECK (status IN ('WARMUP', 'ACTIVE', 'COOLDOWN', 'COMPLETED', 'DISCARDED')),
    started_at timestamptz NOT NULL,
    active_at timestamptz,
    ended_at timestamptz,
    close_reason text,
    duration_seconds bigint,
    avg_fps double precision,
    fps_1_percent_low double precision,
    fps_0_1_percent_low double precision,
    frame_time_std_ms double precision,
    avg_cpu_temp_c double precision,
    peak_cpu_temp_c double precision,
    avg_gpu_temp_c double precision,
    peak_gpu_temp_c double precision,
    avg_gpu_hotspot_c double precision,
    peak_gpu_hotspot_c double precision,
    peak_ram_used_mb double precision,
    peak_vram_used_mb double precision,
    avg_cpu_util_pct double precision,
    avg_gpu_util_pct double precision,
    anomaly_count bigint NOT NULL DEFAULT 0,
    perf_delta_vs_prev double precision,
    report_summary_json jsonb,
    perf_delta_vs_avg5 double precision
);
CREATE INDEX sessions_game_started_idx ON game_sessions (game_id, started_at DESC, id DESC);
CREATE INDEX sessions_driver_started_idx ON game_sessions (driver_version_id, started_at DESC, id DESC);

CREATE TABLE host_status (
    host_id text PRIMARY KEY CHECK (host_id = 'main-gaming-pc'),
    status text NOT NULL CHECK (status IN ('ONLINE', 'OFFLINE')),
    last_seen_at timestamptz,
    last_recorded_at timestamptz,
    driver_id bigint REFERENCES driver_versions (id),
    last_snapshot jsonb,
    current_session_id bigint REFERENCES game_sessions (id),
    cooldown_at timestamptz,
    cooldown_received_at timestamptz
);
INSERT INTO host_status (host_id, status) VALUES ('main-gaming-pc', 'OFFLINE');

CREATE TABLE telemetry_batches (
    batch_id uuid PRIMARY KEY,
    received_at timestamptz NOT NULL
);

CREATE TABLE telemetry_samples (
    recorded_at timestamptz PRIMARY KEY,
    session_id bigint REFERENCES game_sessions (id),
    driver_id bigint NOT NULL REFERENCES driver_versions (id),
    current_fps double precision,
    frametime_p99_ms double precision,
    cpu_temp_c double precision,
    cpu_util_pct double precision,
    cpu_max_core_util_pct double precision,
    cpu_boost_clock_mhz double precision,
    cpu_package_power_w double precision,
    gpu_temp_c double precision,
    gpu_hotspot_c double precision,
    gpu_util_pct double precision,
    gpu_vram_used_mb double precision,
    gpu_vram_total_mb double precision,
    gpu_core_clock_mhz double precision,
    gpu_mem_clock_mhz double precision,
    gpu_board_power_w double precision,
    gpu_fan_rpm double precision,
    ram_used_mb double precision,
    ram_total_mb double precision,
    top_processes jsonb NOT NULL,
    frame_times_ms jsonb NOT NULL,
    game jsonb,
    tracking_game boolean NOT NULL
);
SELECT create_hypertable('telemetry_samples', 'recorded_at', chunk_time_interval => INTERVAL '1 day');
SELECT add_retention_policy('telemetry_samples', INTERVAL '30 days');
CREATE INDEX telemetry_samples_session_time_idx ON telemetry_samples (session_id, recorded_at);

CREATE TABLE process_anomalies (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_id bigint REFERENCES game_sessions (id),
    anomaly_type text NOT NULL,
    severity text NOT NULL,
    detected_at timestamptz NOT NULL,
    process_name text,
    pid bigint,
    executable_path text,
    peak_cpu_pct double precision,
    peak_ram_mb double precision,
    peak_gpu_pct double precision,
    duration_seconds integer NOT NULL DEFAULT 0,
    resolved_at timestamptz,
    message text NOT NULL,
    details jsonb NOT NULL DEFAULT '{}',
    acknowledged boolean NOT NULL DEFAULT false,
    acknowledged_at timestamptz
);
CREATE INDEX anomalies_detected_idx ON process_anomalies (detected_at DESC, id DESC);
CREATE INDEX anomalies_session_idx ON process_anomalies (session_id, detected_at);
CREATE INDEX anomalies_dedup_idx ON process_anomalies (anomaly_type, lower(process_name), detected_at DESC);

CREATE TABLE notification_outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title text NOT NULL,
    payload jsonb NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX notification_outbox_due_idx ON notification_outbox (next_attempt_at, id);
