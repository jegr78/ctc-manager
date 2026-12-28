package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.MatchScoring;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.RaceScoring;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
class SwissTieBreakTest {

	/** A real season under neutral names, one line per round; "w/o" marks a walkover for the team with points. */
	private static final String SEASON = """
			T-09 T-03 79:37, T-04 T-12 77:39, T-01 T-10 63:53, T-11 T-06 89:27, T-08 T-05 31:85, T-14 T-07 84:32, T-02 T-13 73:43
			T-11 T-09 70:46, T-04 T-14 69:47, T-01 T-02 65:51, T-03 T-05 57:59, T-06 T-08 66:50, T-12 T-13 54:62, T-10 T-07 83:33
			T-04 T-11 54:62, T-05 T-01 39:77, T-07 T-03 43:73, T-12 T-08 77:39, T-06 T-09 52:64, T-10 T-02 53:63, T-13 T-14 56:60
			T-01 T-11 78:38, T-08 T-07 73:43, T-06 T-12 45:71, T-02 T-04 50:66, T-05 T-10 72:44, T-09 T-14 73:43, T-13 T-03 40:76
			T-01 T-04 49:67, T-14 T-11 75:41, T-09 T-05 63:53, T-12 T-02 59:57, T-03 T-08 73:41, T-10 T-13 69:47, T-07 T-06 42:74
			T-04 T-09 81:0 w/o, T-07 T-01 41:75, T-11 T-03 78:38, T-05 T-12 79:37, T-02 T-14 81:0 w/o, T-06 T-10 54:62, T-08 T-13 81:35
			T-05 T-04 61:55, T-03 T-14 81:0 w/o, T-13 T-06 36:80, T-09 T-01 77:39, T-12 T-07 79:37, T-02 T-11 56:60, T-10 T-08 72:44
			T-12 T-09 47:69, T-06 T-04 61:55, T-14 T-01 0:81 w/o, T-11 T-05 56:60, T-03 T-10 48:68, T-08 T-02 44:72, T-07 T-13 66:50
			""";

	/** The Challonge ranking of that season after each round. */
	private static final String RANKINGS = """
			T-11 T-05 T-14 T-09 T-04 T-02 T-01 T-10 T-13 T-12 T-03 T-07 T-08 T-06
			T-11 T-04 T-05 T-01 T-02 T-10 T-14 T-09 T-13 T-06 T-03 T-12 T-08 T-07
			T-11 T-01 T-04 T-14 T-09 T-02 T-05 T-13 T-10 T-03 T-06 T-12 T-08 T-07
			T-01 T-11 T-04 T-09 T-05 T-03 T-02 T-14 T-12 T-06 T-10 T-13 T-08 T-07
			T-04 T-09 T-01 T-05 T-14 T-11 T-03 T-12 T-02 T-06 T-10 T-13 T-08 T-07
			T-04 T-01 T-11 T-09 T-05 T-02 T-12 T-14 T-03 T-10 T-06 T-08 T-13 T-07
			T-04 T-01 T-09 T-11 T-05 T-03 T-10 T-12 T-02 T-14 T-06 T-08 T-13 T-07
			T-09 T-01 T-05 T-11 T-04 T-10 T-12 T-02 T-03 T-06 T-14 T-08 T-07 T-13
			""";

	@Mock private MatchRepository matchRepository;
	@Mock private PhaseTeamRepository phaseTeamRepository;
	@Mock private SeasonPhaseService seasonPhaseService;
	@InjectMocks private StandingsService standingsService;

	private final Map<String, Team> teams = new TreeMap<>();
	private final List<Matchday> rounds = new ArrayList<>();
	private final List<Match> matches = new ArrayList<>();
	private final List<PhaseTeam> places = new ArrayList<>();
	private Season season;
	private SeasonPhase phase;

	@BeforeEach
	void setUp() {
		season = new Season("Test Swiss tie-breaks");
		season.setId(UUID.randomUUID());
		phase = PhaseTestFixtures.regularPhase(season,
				new RaceScoring("Test scoring", "20,17,14,12,10,8,7,6,5,4,3,2", "3,2,1", 2), new MatchScoring("Test 3-1-0", 3, 1, 0));
		phase.setFormat(SeasonFormat.SWISS);
		lenient().when(seasonPhaseService.findById(phase.getId())).thenReturn(phase);
		lenient().when(matchRepository.findByMatchdayPhaseId(phase.getId())).thenReturn(matches);
		lenient().when(phaseTeamRepository.findByPhaseId(phase.getId())).thenReturn(places);
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
	void givenARealSwissSeason_whenRankingAfterEachRound_thenTheOrderIsTheOneOfChallonge(int round) {
		// given
		SEASON.lines().forEach(this::playRound);

		// when
		var table = standingsService.standingsThrough(rounds.get(round - 1), null);

		// then
		assertThat(names(table)).as("ranking after round %d", round)
				.containsExactly(RANKINGS.lines().toList().get(round - 1).split(" "));
	}

	@Test
	void givenARealSwissSeason_whenReadingTheFinalTable_thenBothTieBreakValuesAreTheOnesOfChallonge() {
		// given
		SEASON.lines().forEach(this::playRound);

		// when
		var table = standingsService.officialStandings(phase.getId(), null);

		// then
		assertThat(names(table)).as("final ranking").containsExactly(RANKINGS.lines().toList().getLast().split(" "));
		assertThat(table).as("wins against teams with equal points").extracting(TeamStanding::getWinsAgainstTied)
				.containsExactly(2, 1, 0, 1, 0, 0, 2, 0, 0, 0, 0, 0, 1, 0);
		assertThat(table).as("median Buchholz").extracting(TeamStanding::getBuchholz)
				.containsExactly(84, 84, 87, 87, 87, 63, 66, 72, 66, 66, 75, 66, 66, 63);
	}

	@Test
	void givenThreeTeamsWithEqualPoints_whenOneBeatAnother_thenItRanksFirstDespiteTheWorseDifference() {
		// given
		playRound("A B 60:59, C D 90:10");
		playRound("B D 90:10");

		// when
		var table = standingsService.officialStandings(phase.getId(), null);

		// then
		assertThat(names(table)).as("A beat B on equal points").containsExactly("A", "C", "B", "D");
		assertThat(standing("D").getBuchholz()).as("two opponents leave nothing between the highest and the lowest").isZero();
	}

	@Test
	void givenADrawBetweenEqualTeams_whenRanking_thenItIsNoWin() {
		// given
		playRound("A B 50:50");

		// when / then
		assertThat(standing("A").getWinsAgainstTied()).as("A after a draw").isZero();
		assertThat(standing("B").getWinsAgainstTied()).as("B after a draw").isZero();
	}

	@Test
	void givenATieBreakWinAgainstAnEqualTeam_whenRanking_thenItCountsAsAWin() {
		// given
		playRound("B A 50:50");
		matches.getFirst().setTieBreakWinner(teams.get("B"));
		playRound("A C 60:50");

		// when / then
		assertThat(standing("B").getWinsAgainstTied()).as("B won the tie-break against A").isEqualTo(1);
		assertThat(names(standingsService.officialStandings(phase.getId(), null))).containsExactly("B", "A", "C");
	}

	@Test
	void givenARematch_whenRanking_thenEachMatchCounts() {
		// given
		playRound("A B 60:50, C D 60:50");
		playRound("A B 60:50, D C 60:50");
		playRound("C A 60:50, B D 60:50");
		playRound("B A 60:50");
		playRound("B D 60:50");

		// when / then: A and D have 6 and 3 points, B has 9
		assertThat(standing("A").getBuchholz()).as("A met B three times and C once: 9 + 9 stay of 9, 9, 9 and 6").isEqualTo(18);
		assertThat(standing("B").getBuchholz()).as("B met A three times and D twice: 6 + 6 + 3 stay of 6, 6, 6, 3 and 3").isEqualTo(15);
	}

	@Test
	void givenAPairingWithoutResult_whenRanking_thenItIsNoOpponentYet() {
		// given
		playRound("A B 60:50, C D 60:50");
		playRound("A C 60:50, B D 60:50");
		playRound("A D 60:50, C B 60:50");
		int before = standing("D").getBuchholz();
		var next = round();
		matches.add(new Match(next, teams.get("D"), teams.get("A")));

		// when / then
		assertThat(before).as("the middle one of 9, 6 and 3 points").isEqualTo(6);
		assertThat(standing("D").getBuchholz()).as("after the next round is paired").isEqualTo(before);
	}

	@Test
	void givenAByeAndThreeMatches_whenRanking_thenTheByeAddsNoOpponent() {
		// given
		playRound("A B 60:50, C D 60:50");
		playRound("A C 60:50, B D 60:50");
		playRound("A D 60:50, C B 60:50");
		var bye = new Match(round(), teams.get("D"), null);
		bye.setBye(true);
		matches.add(bye);

		// when / then
		assertThat(standing("D").getPoints()).as("the bye is a win").isEqualTo(3);
		assertThat(standing("D").getBuchholz()).as("the middle one of three opponents").isEqualTo(6);
		assertThat(standing("B").getWinsAgainstTied()).as("B beat D, which has as many points through the bye").isEqualTo(1);
		assertThat(standing("D").getWinsAgainstTied()).as("a bye beats nobody").isZero();
	}

	@Test
	void givenAReplacedTeam_whenRanking_thenItsSuccessorHoldsItsWinsAndOpponents() {
		// given
		playRound("Old B 60:50, C D 60:50");
		playRound("New C 60:50, B D 60:50");
		playRound("D New 60:50, B C 60:50");
		playRound("C New 60:50");
		replace("Old", "New");

		// when
		var table = standingsService.officialStandings(phase.getId(), null);

		// then
		assertThat(names(table)).doesNotContain("Old");
		assertThat(table).as("points of the four teams").extracting(TeamStanding::getPoints).containsExactly(6, 6, 6, 3);
		assertThat(standing("New").getWinsAgainstTied()).as("wins over B, by its predecessor, and over C").isEqualTo(2);
		assertThat(standing("New").getBuchholz()).as("opponents with 6, 6, 6 and 3 points").isEqualTo(12);
		assertThat(standing("B").getBuchholz()).as("the successor's points count for its predecessor: 6, 3 and 6").isEqualTo(6);
	}

	@Test
	void givenAMatchBetweenATeamAndItsSuccessor_whenRanking_thenTheTeamIsNotItsOwnOpponent() {
		// given
		playRound("Old New 60:50, B C 60:50");
		playRound("New B 60:50, C D 60:50");
		playRound("New C 60:50, B D 60:50");
		playRound("D New 60:50");
		replace("Old", "New");

		// when / then
		assertThat(standing("New").getBuchholz()).as("the middle one of B with 6, C and D with 3 points").isEqualTo(3);
		assertThat(standing("New").getWinsAgainstTied()).as("a win over itself is none").isZero();
	}

	@Test
	void givenAHomeTeamWithoutAPlace_whenRanking_thenItsMatchCountsOnlyAsAWalkover() {
		// given
		playRound("A B 60:50, C D 60:50");
		playRound("A C 60:50, B D 60:50");
		playRound("A D 60:50, C B 60:50");
		playRound("Gone D 60:50");
		places.removeIf(place -> place.getTeam() == teams.get("Gone"));
		int scored = standing("D").getBuchholz();
		var match = matches.getLast();
		match.setHomeScore(null);
		match.setAwayScore(null);
		match.setWalkoverTeam(match.getHomeTeam());

		// when / then
		assertThat(scored).as("the table does not count the match, the middle one of 9, 6 and 3 points stays").isEqualTo(6);
		assertThat(standing("D").getPoints()).as("the walkover is a win").isEqualTo(3);
		assertThat(standing("D").getBuchholz()).as("its opponent without points replaces the lowest one: 6 + 3").isEqualTo(9);
	}

	@Test
	void givenSwissGroups_whenRankingOneGroup_thenTheRuleHoldsAndTheCombinedTableStaysByDifference() {
		// given
		phase.setLayout(PhaseLayout.GROUPS);
		var group = new SeasonPhaseGroup(phase, "Test group A", 0);
		group.setId(UUID.randomUUID());
		playRound("A B 60:59, C D 90:10");
		playRound("B D 90:10");
		places.forEach(place -> place.setGroup(group));
		lenient().when(phaseTeamRepository.findByPhaseIdAndGroupId(phase.getId(), group.getId())).thenReturn(places);

		// when / then
		assertThat(names(standingsService.officialStandings(phase.getId(), group.getId()))).as("the group").containsExactly("A", "C", "B", "D");
		assertThat(names(standingsService.officialStandings(phase.getId(), null))).as("the combined table").containsExactly("C", "B", "A", "D");
	}

	private TeamStanding standing(String name) {
		return standingsService.officialStandings(phase.getId(), null).stream()
				.filter(standing -> standing.getTeam().getShortName().equals(name)).findFirst().orElseThrow();
	}

	private static List<String> names(List<TeamStanding> table) {
		return table.stream().map(standing -> standing.getTeam().getShortName()).toList();
	}

	private Matchday round() {
		var round = new Matchday(phase, "Test round " + (rounds.size() + 1), rounds.size() + 1);
		round.setId(UUID.randomUUID());
		rounds.add(round);
		return round;
	}

	private void playRound(String pairings) {
		var round = round();
		Arrays.stream(pairings.split(", ")).map(pairing -> pairing.split(" ")).forEach(pairing -> {
			var match = new Match(round, team(pairing[0]), team(pairing[1]));
			match.setId(UUID.randomUUID());
			var score = pairing[2].split(":");
			if (pairing.length > 3) {
				match.setWalkoverTeam(score[0].equals("0") ? match.getHomeTeam() : match.getAwayTeam());
			} else {
				match.setHomeScore(Integer.valueOf(score[0]));
				match.setAwayScore(Integer.valueOf(score[1]));
			}
			matches.add(match);
		});
	}

	private Team team(String name) {
		return teams.computeIfAbsent(name, key -> {
			var team = new Team("Test " + key, key);
			team.setId(UUID.randomUUID());
			season.addTeam(team);
			places.add(PhaseTestFixtures.assignTeam(phase, team, null));
			return team;
		});
	}

	private void replace(String predecessor, String successor) {
		season.findSeasonTeam(teams.get(predecessor)).orElseThrow().setSuccessor(season.findSeasonTeam(teams.get(successor)).orElseThrow());
		places.removeIf(place -> place.getTeam() == teams.get(predecessor));
	}
}
