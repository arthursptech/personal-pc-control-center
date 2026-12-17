-- Each Windows scan includes its own rolling event history. Keep only the newest.
CREATE TABLE hardware_health (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    recorded_at timestamptz NOT NULL,
    report jsonb NOT NULL
);
