package org.ctc.discord.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.ctc.domain.model.BaseEntity;

@Entity
@Getter
@NoArgsConstructor
@Setter
@Table(name = "discord_global_config")
@ToString(exclude = {"announcementWebhookUrl", "raceResultsForumWebhookUrl", "standingsForumWebhookUrl", "infoGraphicsWebhookUrl"})
public class DiscordGlobalConfig extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "guild_id", length = 32, nullable = false)
	private String guildId = "";

	@Column(name = "announcement_webhook_url", length = 500, nullable = false)
	private String announcementWebhookUrl = "";

	@Column(name = "race_results_forum_channel_id", length = 32, nullable = false)
	private String raceResultsForumChannelId = "";

	@Column(name = "standings_forum_channel_id", length = 32, nullable = false)
	private String standingsForumChannelId = "";

	@Column(name = "race_results_forum_webhook_url", length = 500)
	private String raceResultsForumWebhookUrl = "";

	@Column(name = "standings_forum_webhook_url", length = 500)
	private String standingsForumWebhookUrl = "";

	@Column(name = "info_graphics_webhook_url", length = 500)
	private String infoGraphicsWebhookUrl = "";

	@Column(name = "vs_emoji_name", length = 50, nullable = false)
	private String vsEmojiName = "CTC";

	@Column(name = "bot_application_id", length = 32)
	private String botApplicationId;

	@Column(name = "current_match_category_id", length = 32, nullable = false)
	private String currentMatchCategoryId = "";

	@Column(name = "matchday_pairings_template", columnDefinition = "TEXT")
	private String matchdayPairingsTemplate;

    @Column(length = 32, nullable = false)
    private String stewardsChannelId = "";

    @Column(length = 2000, nullable = false)
    private String incidentStaffRoleIds = "";

    @Column(length = 200, nullable = false)
    private String stewardsForumTagIds = "";

    @Column(length = 32)
    private String signupChannelId;

    @Column(length = 32)
    private String teamManagerRoleId;
}
