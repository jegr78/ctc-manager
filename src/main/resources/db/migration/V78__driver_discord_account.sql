ALTER TABLE drivers ADD COLUMN discord_user_id VARCHAR(32) NULL;
ALTER TABLE drivers ADD COLUMN not_on_discord BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE drivers ADD CONSTRAINT uk_drivers_discord_user_id UNIQUE (discord_user_id);
