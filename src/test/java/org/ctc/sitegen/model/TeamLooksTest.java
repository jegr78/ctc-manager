package org.ctc.sitegen.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.junit.jupiter.api.Test;

class TeamLooksTest {

	private final Team team = new Team("Test Alpha", "T-ALF");

	@Test
	void givenLatestSeasonWithoutALogo_whenReadingTheLook_thenTheEarlierLogoStaysWithTheLatestColor() {
		// given
		team.setId(UUID.randomUUID());
		var looks = new TeamLooks(List.of(entry("/uploads/old.png", "#ff0000"), entry(null, "#00ff00")), url -> new SiteLogo("assets" + url, false));

		// when / then
		assertThat(looks.of(team)).isEqualTo(new TeamLook("assets/uploads/old.png", false, "#00ff00"));
	}

	@Test
	void givenLogosInBothSeasons_whenReadingTheLook_thenTheLatestWins() {
		// given
		team.setId(UUID.randomUUID());
		var looks = new TeamLooks(List.of(entry("/uploads/old.png", null), entry("/uploads/new.png", null)), url -> new SiteLogo("assets" + url, false));

		// when / then
		assertThat(looks.of(team).logo()).isEqualTo("assets/uploads/new.png");
	}

	private SeasonTeam entry(String logo, String color) {
		var entry = new SeasonTeam(new Season("Test looks", 2098, 1), team);
		entry.setLogoUrl(logo);
		entry.setPrimaryColor(color);
		return entry;
	}
}
