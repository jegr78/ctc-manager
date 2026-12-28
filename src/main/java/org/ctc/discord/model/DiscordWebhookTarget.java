package org.ctc.discord.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** The webhooks of the Discord configuration that the bot can create itself. */
@Getter
@RequiredArgsConstructor
public enum DiscordWebhookTarget {
	ANNOUNCEMENT("Announcement", false),
	RACE_RESULTS_FORUM("Race-Results Forum", true),
	STANDINGS_FORUM("Standings Forum", true),
	INFO_GRAPHICS("Info Graphics", false);

	private static final int TEXT = 0;
	private static final int ANNOUNCEMENTS = 5;
	private static final int FORUM = 15;

	private final String label;
	private final boolean forum;

	public boolean accepts(int channelType) {
		return forum ? channelType == FORUM : channelType == TEXT || channelType == ANNOUNCEMENTS;
	}

	/** The saved channel ID of a forum; empty for the targets that have none. */
	public String savedChannelId(DiscordGlobalConfig config) {
		return switch (this) {
			case RACE_RESULTS_FORUM -> nullSafe(config.getRaceResultsForumChannelId());
			case STANDINGS_FORUM -> nullSafe(config.getStandingsForumChannelId());
			case ANNOUNCEMENT, INFO_GRAPHICS -> "";
		};
	}

	public String webhookUrl(DiscordGlobalConfig config) {
		return nullSafe(switch (this) {
			case ANNOUNCEMENT -> config.getAnnouncementWebhookUrl();
			case RACE_RESULTS_FORUM -> config.getRaceResultsForumWebhookUrl();
			case STANDINGS_FORUM -> config.getStandingsForumWebhookUrl();
			case INFO_GRAPHICS -> config.getInfoGraphicsWebhookUrl();
		});
	}

	public void setWebhookUrl(DiscordGlobalConfig config, String url) {
		switch (this) {
			case ANNOUNCEMENT -> config.setAnnouncementWebhookUrl(url);
			case RACE_RESULTS_FORUM -> config.setRaceResultsForumWebhookUrl(url);
			case STANDINGS_FORUM -> config.setStandingsForumWebhookUrl(url);
			case INFO_GRAPHICS -> config.setInfoGraphicsWebhookUrl(url);
		}
	}

	private static String nullSafe(String value) {
		return value == null ? "" : value;
	}
}
