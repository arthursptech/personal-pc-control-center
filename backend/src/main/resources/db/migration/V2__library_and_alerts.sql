ALTER TABLE games ADD COLUMN cover_image text;
-- Explicitly removing a cover must not cause a later automatic re-import.
ALTER TABLE games ADD COLUMN auto_cover boolean NOT NULL DEFAULT true;
CREATE TABLE thermal_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    cpu integer NOT NULL DEFAULT 90 CHECK (cpu BETWEEN 40 AND 110),
    gpu integer NOT NULL DEFAULT 85 CHECK (gpu BETWEEN 40 AND 110),
    hotspot integer NOT NULL DEFAULT 100 CHECK (hotspot BETWEEN 40 AND 120)
);
INSERT INTO thermal_settings DEFAULT VALUES;
