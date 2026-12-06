CREATE TABLE racecast_result_drafts (
    id UUID PRIMARY KEY,
    race_id UUID NOT NULL,
    reference VARCHAR(80) NOT NULL,
    revision INT NOT NULL,
    status VARCHAR(16) NOT NULL,
    classification LONGTEXT NOT NULL,
    qualifying LONGTEXT NOT NULL,
    received_at TIMESTAMP NOT NULL,
    decided_at TIMESTAMP NULL,
    CONSTRAINT uk_racecast_result_drafts_race UNIQUE (race_id)
);
