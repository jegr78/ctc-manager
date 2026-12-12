CREATE TABLE info_graphics (
    id UUID PRIMARY KEY,
    season_id UUID NOT NULL,
    sort_index INT NOT NULL,
    title_line1 VARCHAR(20) NOT NULL,
    title_line2 VARCHAR(20) NULL,
    footer VARCHAR(40) NULL,
    bullets VARCHAR(4300) NOT NULL,
    slug VARCHAR(60) NOT NULL,
    show_in_stream BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_info_graphics_season FOREIGN KEY (season_id) REFERENCES seasons(id) ON DELETE CASCADE,
    CONSTRAINT uk_info_graphics_season_slug UNIQUE (season_id, slug)
);

ALTER TABLE discord_global_config ADD COLUMN info_graphics_webhook_url VARCHAR(500) NULL;

ALTER TABLE discord_post ADD COLUMN info_graphic_id UUID NULL;
ALTER TABLE discord_post ADD CONSTRAINT fk_discord_post_info_graphic FOREIGN KEY (info_graphic_id) REFERENCES info_graphics(id) ON DELETE SET NULL;
CREATE INDEX idx_discord_post_info_graphic_id ON discord_post (info_graphic_id);
