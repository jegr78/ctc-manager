package org.ctc.domain.model;

import static org.springframework.util.StringUtils.hasText;

/** The stream of a match, later its recording; one for all races of the match. The streamer can be null. */
public record Broadcast(String url, String streamer) {

	private static final String INVALID_LINK = "This is not a valid web address. "
			+ "Enter one http or https link without a user name, with at most " + WebAddress.MAX_LENGTH + " characters once special characters are encoded, or leave the field empty.";

	/** The broadcast of its playoff or placement matchup when its races belong to one; null for a bye and without a stored web address. */
	public static Broadcast of(Match match) {
		if (match == null || match.isBye()) return null;
		var matchup = match.playoffMatchup();
		return matchup != null ? of(matchup) : of(match.getStreamLink(), match.getStreamer());
	}

	/** Null for a bye and without a stored web address. */
	public static Broadcast of(PlayoffMatchup matchup) {
		return matchup == null || matchup.isBye() ? null : of(matchup.getStreamLink(), matchup.getStreamer());
	}

	/** The broadcast of the matchup of a playoff or placement race, else of its match. */
	public static Broadcast of(Race race) {
		return race.getPlayoffMatchup() != null ? of(race.getPlayoffMatchup()) : of(race.getMatch());
	}

	private static Broadcast of(String link, String streamer) {
		return !hasText(link) ? null : WebAddress.parse(link.strip(), WebAddress.HTTP_OR_HTTPS)
				.map(url -> new Broadcast(url, hasText(streamer) ? streamer.strip() : null)).orElse(null);
	}

	/** The stored form of a typed link or streamer: without outer spaces, null when blank. */
	public static String clean(String text) {
		return hasText(text) ? text.strip() : null;
	}

	/** Tells the admin why {@link #accepts} refused the link. */
	public static String rejection(String link) {
		return WebAddress.hasAmbiguousHost(link) ? "This is not a valid web address. " + WebAddress.AMBIGUOUS_HOST : INVALID_LINK;
	}

	/** Whether a stored link can be shown or is empty. */
	public static boolean isValidLink(String link) {
		return !hasText(link) || WebAddress.parse(link.strip(), WebAddress.HTTP_OR_HTTPS).isPresent();
	}

	/** Whether the link may be saved; text stored before the check may stay as it is. */
	public static boolean accepts(String link, String stored) {
		return isValidLink(link) || stored != null && link.strip().equals(stored.strip());
	}

	/** Fits a coming stream and a recording. */
	public String getLabel() {
		return "Watch the broadcast" + (streamer == null ? "" : " by " + streamer);
	}
}
