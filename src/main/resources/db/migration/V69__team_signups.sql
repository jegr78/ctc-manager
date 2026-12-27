ALTER TABLE seasons ADD COLUMN signup_open BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE seasons ADD COLUMN signup_closes_at TIMESTAMP NULL;
ALTER TABLE discord_global_config ADD COLUMN signup_channel_id VARCHAR(32) NULL;

CREATE TABLE team_signups (
    id UUID PRIMARY KEY,
    season_id UUID NOT NULL,
    status VARCHAR(16) DEFAULT 'OPEN' NOT NULL,
    name VARCHAR(100) NOT NULL,
    short_name VARCHAR(10) NOT NULL,
    primary_color VARCHAR(7) NULL,
    secondary_color VARCHAR(7) NULL,
    accent_color VARCHAR(7) NULL,
    logo_url VARCHAR(500) NULL,
    submitted_at TIMESTAMP(6) NOT NULL,
    decided_at TIMESTAMP(6) NULL,
    internal_reason VARCHAR(500) NULL,
    season_team_id UUID NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_team_signups_season FOREIGN KEY (season_id) REFERENCES seasons(id) ON DELETE CASCADE,
    CONSTRAINT fk_team_signups_season_team FOREIGN KEY (season_team_id) REFERENCES season_teams(id) ON DELETE SET NULL,
    CONSTRAINT chk_team_signups_status CHECK (CASE status WHEN 'OPEN' THEN 1 WHEN 'APPROVED' THEN 1 WHEN 'REJECTED' THEN 1 ELSE 0 END = 1)
);

CREATE TABLE team_signup_people (
    id UUID PRIMARY KEY,
    signup_id UUID NOT NULL,
    role VARCHAR(16) NOT NULL,
    sort_index INT DEFAULT 0 NOT NULL,
    name VARCHAR(64) NOT NULL,
    discord_name VARCHAR(64) NULL,
    discord_user_id VARCHAR(32) NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_team_signup_people_signup FOREIGN KEY (signup_id) REFERENCES team_signups(id) ON DELETE CASCADE,
    CONSTRAINT chk_team_signup_people_role CHECK (CASE role WHEN 'MANAGER' THEN 1 WHEN 'STEWARD' THEN 1 WHEN 'BROADCASTER' THEN 1 ELSE 0 END = 1)
);

CREATE TABLE season_team_people (
    id UUID PRIMARY KEY,
    season_team_id UUID NOT NULL,
    role VARCHAR(16) NOT NULL,
    sort_index INT DEFAULT 0 NOT NULL,
    name VARCHAR(64) NOT NULL,
    discord_user_id VARCHAR(32) NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_season_team_people_season_team FOREIGN KEY (season_team_id) REFERENCES season_teams(id) ON DELETE CASCADE,
    CONSTRAINT chk_season_team_people_role CHECK (CASE role WHEN 'MANAGER' THEN 1 WHEN 'STEWARD' THEN 1 WHEN 'BROADCASTER' THEN 1 ELSE 0 END = 1)
);
