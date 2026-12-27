package org.ctc.admin.dto;

import java.util.List;

public record MatchdayGraphicData(
		String matchdayLabel,
		String seasonName,
		String seasonYear,
		String ctcLogoBase64,
		String fontBase64,
		List<MatchGraphicRow> matches,
		String seasonTitle
) {

	public MatchdayGraphicData(String matchdayLabel, String seasonName, String seasonYear, String ctcLogoBase64,
	                           String fontBase64, List<MatchGraphicRow> matches) {
		this(matchdayLabel, seasonName, seasonYear, ctcLogoBase64, fontBase64, matches,
				seasonName.contains(seasonYear) ? seasonName : seasonName + " " + seasonYear);
	}

	public record MatchGraphicRow(
			String homeTeamName,
			String homeTeamShortName,
			String homeLogoBase64,
			String homePrimaryColor,
			String homeSecondaryColor,
			String homeAccentColor,
			int homeSeed,
			String homeRecord,
			String awayTeamName,
			String awayTeamShortName,
			String awayLogoBase64,
			String awayPrimaryColor,
			String awaySecondaryColor,
			String awayAccentColor,
			int awaySeed,
			String awayRecord,
			String scheduledDateTime,
			Integer homeScore,
			Integer awayScore,
			java.util.UUID pairingId,
			String groupName,
			boolean notPlayed
	) {
		/** The seed "#3" of a team in a bracket, empty without one. */
		public String homeSeedLabel() {
			return org.ctc.domain.service.BracketSeeds.label(homeSeed);
		}

		public String awaySeedLabel() {
			return org.ctc.domain.service.BracketSeeds.label(awaySeed);
		}

		/** The start time, or why there is none. */
		public String scheduleText() {
			return notPlayed ? "Not played" : scheduledDateTime != null ? scheduledDateTime : "TBD";
		}

		/** The score, or why there will be none; empty while it is open. */
		public String scoreText() {
			return notPlayed ? "Not played" : homeScore != null ? homeScore + " : " + awayScore : "";
		}

		public MatchGraphicRow(String homeTeamName, String homeTeamShortName, String homeLogoBase64, String homePrimaryColor,
		                       String homeSecondaryColor, String homeAccentColor, int homeSeed, String homeRecord,
		                       String awayTeamName, String awayTeamShortName, String awayLogoBase64, String awayPrimaryColor,
		                       String awaySecondaryColor, String awayAccentColor, int awaySeed, String awayRecord,
		                       String scheduledDateTime, Integer homeScore, Integer awayScore, java.util.UUID pairingId,
		                       String groupName) {
			this(homeTeamName, homeTeamShortName, homeLogoBase64, homePrimaryColor, homeSecondaryColor, homeAccentColor,
					homeSeed, homeRecord, awayTeamName, awayTeamShortName, awayLogoBase64, awayPrimaryColor,
					awaySecondaryColor, awayAccentColor, awaySeed, awayRecord, scheduledDateTime, homeScore, awayScore,
					pairingId, groupName, false);
		}

		public MatchGraphicRow(String homeTeamName, String homeTeamShortName, String homeLogoBase64, String homePrimaryColor,
		                       String homeSecondaryColor, String homeAccentColor, int homeSeed, String homeRecord,
		                       String awayTeamName, String awayTeamShortName, String awayLogoBase64, String awayPrimaryColor,
		                       String awaySecondaryColor, String awayAccentColor, int awaySeed, String awayRecord,
		                       String scheduledDateTime, Integer homeScore, Integer awayScore, java.util.UUID pairingId) {
			this(homeTeamName, homeTeamShortName, homeLogoBase64, homePrimaryColor, homeSecondaryColor, homeAccentColor,
					homeSeed, homeRecord, awayTeamName, awayTeamShortName, awayLogoBase64, awayPrimaryColor,
					awaySecondaryColor, awayAccentColor, awaySeed, awayRecord, scheduledDateTime, homeScore, awayScore,
					pairingId, null, false);
		}
	}
}
