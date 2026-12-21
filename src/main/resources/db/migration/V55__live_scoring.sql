CREATE TABLE live_leg_states (
    id UUID PRIMARY KEY,
    race_id UUID NOT NULL,
    mode VARCHAR(16) NOT NULL,
    revision INT NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT uk_live_leg_states_race UNIQUE (race_id),
    CONSTRAINT chk_live_leg_states_mode CHECK (CASE WHEN mode IN ('TELEMETRY', 'MANUAL') THEN 1 ELSE 0 END = 1)
);

CREATE TABLE live_leg_entries (
    id UUID PRIMARY KEY,
    state_id UUID NOT NULL,
    driver_id UUID NOT NULL,
    race_position INT NULL,
    quali_position INT NULL,
    fastest_lap BOOLEAN NOT NULL,
    CONSTRAINT fk_live_leg_entries_state FOREIGN KEY (state_id) REFERENCES live_leg_states(id) ON DELETE CASCADE,
    CONSTRAINT uk_live_leg_entries_driver UNIQUE (state_id, driver_id)
);

CREATE TABLE live_share_tokens (
    id UUID PRIMARY KEY,
    reference VARCHAR(64) NOT NULL,
    token VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    CONSTRAINT uk_live_share_tokens_token UNIQUE (token)
);
