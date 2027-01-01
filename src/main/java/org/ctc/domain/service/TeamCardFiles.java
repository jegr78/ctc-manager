package org.ctc.domain.service;

import org.ctc.domain.model.SeasonTeam;

/** Where the pictures of a season's teams lie below the upload directory. */
public final class TeamCardFiles {

	private TeamCardFiles() {
	}

	/** The short name of the team without characters that a path or a download header could misread. */
	public static String fileName(SeasonTeam seasonTeam) {
		return seasonTeam.getTeam().getShortName().replaceAll("[^a-zA-Z0-9._-]", "_");
	}

	public static String card(SeasonTeam seasonTeam) {
		return "team-cards/" + seasonTeam.getSeason().getId() + "/" + fileName(seasonTeam) + ".png";
	}

	/** The design of the team for {@code /stats team}, without name and figures. */
	public static String statsBackground(SeasonTeam seasonTeam) {
		return "team-cards/" + seasonTeam.getSeason().getId() + "/stats/" + fileName(seasonTeam) + ".png";
	}
}
