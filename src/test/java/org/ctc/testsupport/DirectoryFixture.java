package org.ctc.testsupport;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.SeasonManagementService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Two committed seasons for the public directories. In the later one 60 drivers race, driver 1 with the most points, and
 * 30 teams are registered: Alpha beats Bravo, a sub-team registered with its parent like in the admin, and the others have no match. In the earlier one, without any
 * result, the first driver was registered for Echo and Alpha and Echo were in the field.
 */
@Component
@RequiredArgsConstructor
public class DirectoryFixture {

	public static final int DRIVERS = 60;
	public static final int TEAMS = 30;
	private static final int GRID = 12;

	private final TestHelper helper;
	private final TransactionTemplate transactions;
	private final SeasonRepository seasons;
	private final TeamRepository teams;
	private final SeasonManagementService seasonManagement;
	private final DriverRepository drivers;
	private final MatchRepository matches;
	private final PhaseTeamRepository phaseTeams;
	private final RaceResultRepository results;
	private final RaceLineupRepository lineups;

	/** {@code idle} is registered without a result and without a table row for his team. */
	public record Fixture(String id, Season earlier, Season later, Team alpha, Team bravoParent, Team bravo, Team echo, List<Driver> drivers,
	                      Driver idle, List<UUID> teamIds) {
	}

	public Fixture create() {
		return transactions.execute(status -> {
			var id = UUID.randomUUID().toString().substring(0, 6);
			var alpha = helper.createTeam("Test Alpha " + id, "T-A" + id);
			var bravoParent = helper.createTeam("Test Bravo " + id, "T-B" + id);
			var bravo = helper.createSubTeam("Test Bravo Two " + id, "T-B2" + id, bravoParent);
			var echo = helper.createTeam("Test Echo " + id, "T-E" + id);
			var others = IntStream.rangeClosed(1, TEAMS - 3).mapToObj(number -> helper.createTeam("Test Idle %02d %s".formatted(number, id), "T-I%02d%s".formatted(number, id))).toList();

			var earlier = season("Test_Directory_Early_" + id, 2095, List.of(alpha, echo));
			var field = new ArrayList<>(List.of(alpha, echo));
			field.addAll(others);
			var later = season("Test_Directory_" + id, 2096, field);

			seasonManagement.addTeamToSeason(later.getId(), bravo.getId());

			var racing = IntStream.rangeClosed(1, DRIVERS).mapToObj(number -> helper.createDriver("Test_Dir_%s_%02d".formatted(id, number), "Test driver " + number)).toList();
			helper.createSeasonDriver(earlier, racing.getFirst(), echo);
			for (int race = 0; race < DRIVERS / GRID; race++) {
				var day = helper.createMatchdayInRegularPhase(later, "Test day " + (race + 1), race + 1);
				var match = helper.createMatch(day, alpha, bravo);
				match.setHomeScore(50);
				match.setAwayScore(40);
				matches.save(match);
				var held = helper.createRace(day, match);
				for (int position = 1; position <= GRID; position++) {
					int number = race * GRID + position;
					var driver = racing.get(number - 1);
					var team = position % 2 == 1 ? alpha : bravo;
					helper.createSeasonDriver(later, driver, team);
					lineups.save(new RaceLineup(held, driver, team));
					var result = new RaceResult(held, driver, position, position, position == 2);
					result.setPointsTotal(200 - number);
					results.save(result);
				}
			}
			var idle = helper.createDriver("Test_Dir_" + id + "_idle", "Test idle driver");
			helper.createSeasonDriver(later, idle, others.getFirst());

			var teamIds = new ArrayList<>(List.of(alpha.getId(), echo.getId()));
			others.forEach(team -> teamIds.add(team.getId()));
			return new Fixture(id, earlier, later, alpha, bravoParent, bravo, echo, racing, idle, teamIds);
		});
	}

	private Season season(String name, int year, List<Team> field) {
		var season = helper.createSeason(name, year, 1);
		field.forEach(season::addTeam);
		season = seasons.save(season);
		var regular = season.getPhases().getFirst();
		field.forEach(team -> phaseTeams.save(new PhaseTeam(regular, team)));
		return season;
	}

	public void delete(Fixture fixture) {
		transactions.executeWithoutResult(status -> {
			for (var id : List.of(fixture.earlier().getId(), fixture.later().getId())) {
				var season = seasons.findById(id).orElseThrow();
				season.getPhases().forEach(phase -> phaseTeams.deleteAll(phaseTeams.findByPhaseId(phase.getId())));
				phaseTeams.flush();
				helper.deleteSeasonCascade(season);
				seasons.flush();
			}
			drivers.deleteAllById(fixture.drivers().stream().map(Driver::getId).toList());
			drivers.deleteById(fixture.idle().getId());
			teams.deleteById(fixture.bravo().getId());
			teams.flush();
			teams.deleteById(fixture.bravoParent().getId());
			teams.deleteAllById(fixture.teamIds());
		});
	}
}
