CREATE TABLE racecast_keys (
    id UUID PRIMARY KEY,
    label VARCHAR(60) NOT NULL,
    key_hash CHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NULL,
    CONSTRAINT uk_racecast_keys_hash UNIQUE (key_hash)
);
