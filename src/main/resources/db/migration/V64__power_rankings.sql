CREATE TABLE power_rankings (
    id UUID PRIMARY KEY,
    season_id UUID NOT NULL,
    matchday_id UUID NULL,
    playoff_round_id UUID NULL,
    subtitle VARCHAR(120) NULL,
    team_order VARCHAR(4000) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_power_rankings_season FOREIGN KEY (season_id) REFERENCES seasons(id) ON DELETE CASCADE,
    CONSTRAINT fk_power_rankings_matchday FOREIGN KEY (matchday_id) REFERENCES matchdays(id) ON DELETE CASCADE,
    CONSTRAINT fk_power_rankings_round FOREIGN KEY (playoff_round_id) REFERENCES playoff_rounds(id) ON DELETE CASCADE,
    CONSTRAINT uk_power_rankings_matchday UNIQUE (matchday_id),
    CONSTRAINT uk_power_rankings_round UNIQUE (playoff_round_id)
);
