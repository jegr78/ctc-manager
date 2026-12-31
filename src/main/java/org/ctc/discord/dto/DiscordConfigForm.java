package org.ctc.discord.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.Map;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.discord.DiscordWebhookUrls;
import org.ctc.discord.model.DiscordWebhookTarget;

@Getter
@NoArgsConstructor
@Setter
public class DiscordConfigForm {

	@Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
	private String guildId = "";

	@Size(max = 500)
	@DiscordWebhookUrl
	private String announcementWebhookUrl = "";

	@Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
	private String raceResultsForumChannelId = "";

	@Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
	private String standingsForumChannelId = "";

	@Size(max = 500)
	@DiscordWebhookUrl
	private String raceResultsForumWebhookUrl = "";

	@Size(max = 500)
	@DiscordWebhookUrl
	private String standingsForumWebhookUrl = "";

	@Size(max = 500)
	@DiscordWebhookUrl
	private String infoGraphicsWebhookUrl = "";

	@NotBlank
	@Size(max = 50)
	private String vsEmojiName = "CTC";

	@Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
	private String botApplicationId;

	@Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
	private String currentMatchCategoryId = "";

	@Size(max = 4000, message = "Template must be at most 4000 characters")
	private String matchdayPairingsTemplate = "";

    @Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
    private String stewardsChannelId = "";
    @Size(max = 2000)
    @Pattern(regexp = "^$|^[0-9]{17,20}(,[0-9]{17,20}){0,59}$", message = "Use comma-separated staff role IDs")
    private String incidentStaffRoleIds = "";
    @Size(max = 200)
    @Pattern(regexp = "^$|^[0-9]{17,20}(,[0-9]{17,20}){0,4}$", message = "Use at most five comma-separated forum tag IDs")
    private String stewardsForumTagIds = "";

    @Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
    private String signupChannelId = "";

    @Pattern(regexp = DiscordSnowflake.PATTERN, message = DiscordSnowflake.MESSAGE)
    private String teamManagerRoleId = "";

	/** Channel for a new webhook, used for that one request and never saved. */
	private String announcementChannelId = "";

	/** Channel for a new webhook, used for that one request and never saved. */
	private String infoGraphicsChannelId = "";

	/** Fingerprints of the stored webhooks the page was loaded with, by the name of their target. */
	private Map<String, String> loadedWebhooks = new HashMap<>();

	public String webhookUrl(DiscordWebhookTarget target) {
		return switch (target) {
			case ANNOUNCEMENT -> announcementWebhookUrl;
			case RACE_RESULTS_FORUM -> raceResultsForumWebhookUrl;
			case STANDINGS_FORUM -> standingsForumWebhookUrl;
			case INFO_GRAPHICS -> infoGraphicsWebhookUrl;
		};
	}

	public String channelId(DiscordWebhookTarget target) {
		return switch (target) {
			case ANNOUNCEMENT -> announcementChannelId;
			case RACE_RESULTS_FORUM -> raceResultsForumChannelId;
			case STANDINGS_FORUM -> standingsForumChannelId;
			case INFO_GRAPHICS -> infoGraphicsChannelId;
		};
	}

	/** Empties the channel ID that was typed for one creation; a saved forum channel ID stays. */
	public void clearTypedChannelId(DiscordWebhookTarget target) {
		if (target == DiscordWebhookTarget.ANNOUNCEMENT) {
			announcementChannelId = "";
		} else if (target == DiscordWebhookTarget.INFO_GRAPHICS) {
			infoGraphicsChannelId = "";
		}
	}

	/** Puts the stored webhook into its field and remembers it as the one the page shows. */
	public void showWebhook(DiscordWebhookTarget target, String storedUrl) {
		switch (target) {
			case ANNOUNCEMENT -> announcementWebhookUrl = storedUrl;
			case RACE_RESULTS_FORUM -> raceResultsForumWebhookUrl = storedUrl;
			case STANDINGS_FORUM -> standingsForumWebhookUrl = storedUrl;
			case INFO_GRAPHICS -> infoGraphicsWebhookUrl = storedUrl;
		}
		rememberStoredWebhook(target, storedUrl);
	}

	/** Remembers the stored webhook but keeps what was typed into its field. */
	public void rememberStoredWebhook(DiscordWebhookTarget target, String storedUrl) {
		loadedWebhooks.put(target.name(), DiscordWebhookUrls.fingerprint(storedUrl));
	}

	/** Whether the page said which webhook it was loaded with. */
	public boolean knowsWebhook(DiscordWebhookTarget target) {
		return loadedWebhooks.get(target.name()) != null && !loadedWebhooks.get(target.name()).isEmpty();
	}

	/** Whether the page was loaded with this webhook as the stored one. */
	public boolean showsWebhook(DiscordWebhookTarget target, String url) {
		return DiscordWebhookUrls.fingerprint(url).equals(loadedWebhooks.get(target.name()));
	}

    @AssertTrue(message = "Configure the stewards parent and staff roles together")
    public boolean isIncidentDestinationComplete() {
        boolean parent = stewardsChannelId != null && !stewardsChannelId.isEmpty();
        boolean staff = incidentStaffRoleIds != null && !incidentStaffRoleIds.isEmpty();
        boolean tags = stewardsForumTagIds != null && !stewardsForumTagIds.isEmpty();
        return parent == staff && (!tags || parent);
    }
    @AssertTrue(message = "Use each staff role and forum tag only once")
    public boolean isIncidentIdsUnique() {
        for(String value:new String[]{incidentStaffRoleIds,stewardsForumTagIds}) {
            if(value==null || value.isEmpty())continue;
            var ids=java.util.List.of(value.split(",",-1));
            if(new java.util.HashSet<>(ids).size()!=ids.size())return false;
        }
        return true;
    }
}
