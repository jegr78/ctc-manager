ALTER TABLE race_results ADD COLUMN outcome VARCHAR(10) DEFAULT 'FINISHED' NOT NULL;
ALTER TABLE race_results ADD COLUMN race_points_switched BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE race_results DROP CONSTRAINT chk_result_dsq_points;
ALTER TABLE race_results ADD CONSTRAINT chk_result_dsq_points CHECK (disqualified = FALSE OR race_points_switched = TRUE OR points_race = 0);
ALTER TABLE race_results ADD CONSTRAINT chk_result_outcome CHECK (CASE outcome WHEN 'FINISHED' THEN 1 WHEN 'DNF' THEN 1 WHEN 'DNS' THEN 1 ELSE 0 END = 1);
ALTER TABLE race_results ADD CONSTRAINT chk_result_points_switch CHECK (CASE race_points_switched WHEN FALSE THEN 1 WHEN TRUE THEN 1 ELSE 0 END = 1);
