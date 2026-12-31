ALTER TABLE discord_global_config ADD COLUMN team_manager_role_id VARCHAR(32) NULL;

CREATE TABLE roster_requests (
    id UUID PRIMARY KEY,
    season_id UUID NOT NULL,
    team_id UUID NOT NULL,
    kind VARCHAR(16) NOT NULL,
    driver_id UUID NULL,
    psn_id VARCHAR(16) NULL,
    display_name VARCHAR(64) NULL,
    batch_id UUID NOT NULL,
    position INT NOT NULL,
    channel_id VARCHAR(32) NOT NULL,
    submitted_by VARCHAR(32) NOT NULL,
    submitted_at TIMESTAMP(6) NOT NULL,
    status VARCHAR(16) DEFAULT 'OPEN' NOT NULL,
    decided_by VARCHAR(128) NULL,
    decided_at TIMESTAMP(6) NULL,
    reason VARCHAR(300) NULL,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_roster_requests_season FOREIGN KEY (season_id) REFERENCES seasons(id) ON DELETE CASCADE,
    CONSTRAINT fk_roster_requests_team FOREIGN KEY (team_id) REFERENCES teams(id),
    CONSTRAINT fk_roster_requests_driver FOREIGN KEY (driver_id) REFERENCES drivers(id),
    CONSTRAINT uk_roster_requests_position UNIQUE (batch_id, position),
    CONSTRAINT chk_roster_requests_kind CHECK (CASE kind WHEN 'ADD' THEN 1 WHEN 'REMOVE' THEN 1 WHEN 'RENAME' THEN 1 WHEN 'BRING_BACK' THEN 1 ELSE 0 END = 1),
    CONSTRAINT chk_roster_requests_status CHECK (CASE status WHEN 'OPEN' THEN 1 WHEN 'APPROVED' THEN 1 WHEN 'REJECTED' THEN 1 WHEN 'WITHDRAWN' THEN 1 WHEN 'CLOSED' THEN 1 ELSE 0 END = 1)
);
