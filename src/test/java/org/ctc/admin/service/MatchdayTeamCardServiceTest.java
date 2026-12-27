package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipInputStream;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.service.StandingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MatchdayTeamCardServiceTest {

	private final MatchdayRepository matchdays = mock(MatchdayRepository.class);
	private final StandingsService standings = mock(StandingsService.class);
	private final TeamCardService teamCards = mock(TeamCardService.class);
	private final MatchdayTeamCardService service = new MatchdayTeamCardService(matchdays, standings, teamCards, mock(org.ctc.domain.service.PowerRankingService.class));
	private final Season season = new Season("Test cards", 2099, 1);
	private final Team parent = team("Test parent", "T-PAR");
	private final Team sub = team("Test sub", "T-SUB");
	private final Team other = team("Test other", "T-OTH");
	private Matchday matchday;

	@BeforeEach
	void setUp() {
		season.setId(UUID.randomUUID());
		sub.setParentTeam(parent);
		parent.getSubTeams().add(sub);
		List.of(parent, sub, other).forEach(season::addTeam);
		matchday = new Matchday(new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.LEAGUE, 0), "MD 2", 2);
		matchday.setId(UUID.randomUUID());
		var playoff = new Matchday(new SeasonPhase(season, PhaseType.PLAYOFF, PhaseLayout.BRACKET, 1), "Final", 100);
		playoff.setId(UUID.randomUUID());
		when(matchdays.findBySeasonIdOrderBySortIndexAsc(season.getId())).thenReturn(List.of(matchday, playoff));
	}

	@Test
	void givenSeasonWithPlayoffs_whenListingTheChoices_thenOnlyRegularMatchdaysAreOffered() {
		assertThat(service.choices(season)).extracting(MatchdayTeamCardService.Choice::label).containsExactly("Before MD 2");
	}

	@Test
	void givenGroupsWithOneLetter_whenListingTheChoices_thenEachNamesItsGroup() {
		// given
		var groupD = new org.ctc.domain.model.SeasonPhaseGroup(matchday.getPhase(), "D", 0);
		matchday.setGroup(groupD);

		// when / then
		assertThat(service.choices(season)).extracting(MatchdayTeamCardService.Choice::label).containsExactly("Before MD 2 · D");
	}

	@Test
	void givenTableBeforeTheMatchday_whenListingTheCards_thenTheyShowItsFigures() {
		// given
		var standing = new StandingsService.TeamStanding(other);
		standing.addWin();
		standing.addMatchPoints(3);
		when(standings.standingsBefore(matchday, null)).thenReturn(List.of(standing));

		// when
		var cards = service.cards(season, matchday);

		// then
		assertThat(cards).as("a parent with a sub-team in the season has no card")
				.extracting(card -> card.seasonTeam().getTeam().getShortName() + " " + card.points() + " " + card.record())
				.containsExactlyInAnyOrder("T-SUB 0 0 - 0 - 0", "T-OTH 3 1 - 0 - 0");
	}

	@Test
	void givenMatchday_whenZipping_thenEveryTeamHasItsCardBeforeTheMatchday() throws Exception {
		// given
		when(teamCards.cardBefore(any(), org.mockito.ArgumentMatchers.eq(matchday))).thenReturn(new byte[] {7});

		// when
		var names = new java.util.ArrayList<String>();
		try (var zip = new ZipInputStream(new ByteArrayInputStream(service.zip(season, matchday.getId())))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				names.add(entry.getName());
				assertThat(zip.readAllBytes()).containsExactly(7);
			}
		}

		// then
		assertThat(names).containsExactlyInAnyOrder("T-SUB-card.png", "T-OTH-card.png");
	}

	@Test
	void givenShortNamesThatDifferOnlyInUnsafeCharacters_whenZipping_thenEachTeamKeepsItsOwnCard() throws Exception {
		// given
		sub.setShortName("A/B");
		other.setShortName("A\\B");
		season.addTeam(team("Test third", "A_B"));
		when(teamCards.cardBefore(any(), org.mockito.ArgumentMatchers.eq(matchday))).thenAnswer(call ->
				call.<org.ctc.domain.model.SeasonTeam>getArgument(0).getTeam().getName().getBytes(java.nio.charset.StandardCharsets.UTF_8));

		// when
		var cards = new java.util.HashMap<String, String>();
		try (var zip = new ZipInputStream(new ByteArrayInputStream(service.zip(season, matchday.getId())))) {
			for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				cards.put(entry.getName(), new String(zip.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
			}
		}

		// then
		assertThat(cards).containsOnlyKeys("A_B-card.png", "A_B-2-card.png", "A_B-3-card.png");
		assertThat(cards.values()).containsExactlyInAnyOrder("Test sub", "Test other", "Test third");
	}

	@Test
	void givenMatchdayOfAnotherSeason_whenReadingACard_thenItIsNotFound() {
		assertThatThrownBy(() -> service.card(season.getSeasonTeams().getLast(), UUID.randomUUID()))
				.isInstanceOf(EntityNotFoundException.class);
	}

	private static Team team(String name, String shortName) {
		var team = new Team(name, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}
}
