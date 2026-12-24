ALTER TABLE seasons ADD COLUMN race_distance_unit VARCHAR(16) DEFAULT 'LAPS' NOT NULL;
ALTER TABLE seasons ADD CONSTRAINT chk_season_race_distance_unit
    CHECK (CASE race_distance_unit WHEN 'LAPS' THEN 1 WHEN 'MINUTES' THEN 1 ELSE 0 END = 1);
