ALTER TABLE race_results ADD COLUMN outcome VARCHAR(10) DEFAULT 'FINISHED' NOT NULL;
ALTER TABLE race_results ADD COLUMN dnf_without_points BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE race_results ADD COLUMN dsq_keeps_points BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE race_results DROP CONSTRAINT chk_result_dsq_points;
ALTER TABLE race_results ADD CONSTRAINT chk_result_dsq_points CHECK (disqualified = FALSE OR dsq_keeps_points = TRUE OR points_race = 0);
ALTER TABLE race_results ADD CONSTRAINT chk_result_outcome CHECK (CASE outcome WHEN 'FINISHED' THEN 1 WHEN 'DNF' THEN 1 WHEN 'DNS' THEN 1 ELSE 0 END = 1);
ALTER TABLE race_results ADD CONSTRAINT chk_result_dnf_points CHECK (dnf_without_points = FALSE OR outcome = 'DNF');
ALTER TABLE race_results ADD CONSTRAINT chk_result_dsq_keeps CHECK (dsq_keeps_points = FALSE OR disqualified = TRUE);
ALTER TABLE race_results ADD CONSTRAINT chk_result_dns CHECK (outcome <> 'DNS' OR (position = 0 AND quali_position = 0 AND fastest_lap = FALSE AND disqualified = FALSE AND points_total = 0));
