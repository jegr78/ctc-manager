ALTER TABLE playoff_rounds ADD COLUMN best_place INT DEFAULT 1 NOT NULL;
ALTER TABLE playoff_matchups ADD COLUMN loser_next_matchup_id UUID NULL;
ALTER TABLE playoff_matchups ADD CONSTRAINT fk_pm_loser_next FOREIGN KEY (loser_next_matchup_id) REFERENCES playoff_matchups(id);
