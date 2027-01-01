package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.stats.StatsLookupException;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.TeamStats;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class TeamStatsServiceIT {
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired TeamStatsService service;
    @Autowired StatsSeasonService seasonService;
    @Autowired org.ctc.admin.service.StoredTeamCards storedCards;
    @Autowired org.ctc.admin.service.TeamCardService teamCards;
    @org.springframework.beans.factory.annotation.Value("${app.upload-dir:uploads}") String uploadDir;
    @Autowired StandingsService standings;
    @Autowired SeasonPhaseService phases;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired DriverRepository drivers;
    @Autowired MatchRepository matches;
    @Autowired RaceRepository races;
    @Autowired RaceResultRepository results;
    @Autowired RaceLineupRepository lineups;
    @Autowired PhaseTeamRepository phaseTeams;
    @Autowired PlayoffRepository playoffs;
    @Autowired PlayoffService playoffService;
    @Autowired PlayoffSeedingService seeding;
    @Autowired SeasonManagementService seasonManagement;
    final List<UUID> driverIds = new ArrayList<>();
    String suffix;
    TestHelper.SeasonFixture fixture;
    Team subTeam;
    Team parentOnly;
    Team parentSub;
    UUID playoff;
    final List<UUID> successorIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        // given
        suffix = UUID.randomUUID().toString().substring(0, 8);
        tx.executeWithoutResult(status -> {
            fixture = helper.createFullSeasonFixture("T-STT" + suffix);
            subTeam = helper.createSubTeam("T-STT" + suffix + " Away B", "T-STT" + suffix + "_AWB", fixture.awayTeam());
            var regular = phases.findRegularPhase(fixture.season().getId());
            parentOnly = helper.createTeam("T-STT" + suffix + " Parent", "T-STT" + suffix + "_PAR");
            parentSub = helper.createSubTeam("T-STT" + suffix + " Parent X", "T-STT" + suffix + "_PAX", parentOnly);
            for (var team : List.of(fixture.homeTeam(), fixture.awayTeam(), subTeam, parentSub)) phaseTeams.save(new PhaseTeam(regular, team));
            var leader = driver("TSTA" + suffix);
            var second = driver("TSTB" + suffix);
            var rival = driver("TSTC" + suffix);
            scored(fixture.match(), 60, 40);
            fielded(fixture.race(), leader, fixture.homeTeam(), 1, 25);
            fielded(fixture.race(), second, fixture.homeTeam(), 2, 10);
            fielded(fixture.race(), rival, fixture.awayTeam(), 3, 8);
            var day = helper.createMatchday(fixture.season(), "T-STT" + suffix + " MD2", 2);
            var subMatch = helper.createMatch(day, fixture.homeTeam(), subTeam);
            scored(subMatch, 30, 50);
            var subRace = helper.createRace(day, subMatch);
            fielded(subRace, rival, subTeam, 1, 25);
            fielded(subRace, leader, fixture.homeTeam(), 2, 18);
            var parentDay = helper.createMatchday(fixture.season(), "T-STT" + suffix + " MD3", 3);
            var parentMatch = helper.createMatch(parentDay, parentSub, fixture.awayTeam());
            scored(parentMatch, 20, 10);
            fielded(helper.createRace(parentDay, parentMatch), driver("TSTD" + suffix), parentSub, 1, 25);
        });
        playoff = playoffService.createPlayoff(fixture.season().getId(), "Test stats final", 2).getId();
        UUID finalMatchup = tx.execute(status -> playoffs.findById(playoff).orElseThrow().getRounds().getLast().getMatchups().stream()
                .min(Comparator.comparingInt(PlayoffMatchup::getBracketPosition)).orElseThrow().getId());
        seeding.seedTeam(finalMatchup, fixture.homeTeam().getId(), 1);
        seeding.seedTeam(finalMatchup, subTeam.getId(), 2);
        playoffService.setWinnerManually(finalMatchup, fixture.homeTeam().getId(), "Test final decided");
        service.clearCaches();
        seasonService.clearCaches();
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            lineups.deleteAll(lineups.findByRaceMatchdaySeasonId(season.getId()));
            lineups.flush();
            races.deleteAll(races.findByMatchdaySeasonId(season.getId()));
            races.flush();
            var bracket = playoffs.findById(playoff).orElseThrow();
            bracket.getRounds().forEach(round -> round.getMatchups().forEach(matchup -> matchup.setNextMatchup(null)));
            playoffs.flush();
            playoffs.delete(bracket);
            playoffs.flush();
            season.getPhases().forEach(phase -> phaseTeams.deleteAll(phaseTeams.findByPhaseId(phase.getId())));
            phaseTeams.flush();
            helper.deleteSeasonCascade(season);
            seasons.flush();
            drivers.deleteAllById(driverIds);
            teams.deleteAllById(successorIds);
            teams.deleteAllById(List.of(subTeam.getId(), parentSub.getId()));
            teams.flush();
            teams.deleteAllById(List.of(fixture.homeTeam().getId(), fixture.awayTeam().getId(), parentOnly.getId()));
        });
    }

    @Test
    void givenSeasonScope_whenReadingTeamStats_thenMatchTheWebsiteStandingsRow() {
        // when
        var stats = service.stats("t-stt" + suffix + "_hom", period());
        // then
        assertThat(stats.bestPlace()).as("only alltime").isZero();
        var table = tx.execute(status -> standings.calculateStandings(phases.findRegularPhase(fixture.season().getId()).getId(), null));
        var row = table.stream().filter(standing -> standing.getTeam().getId().equals(fixture.homeTeam().getId())).findFirst().orElseThrow();
        assertThat(stats.rank()).as("the rank is the team's position in the website standings").isEqualTo(table.indexOf(row) + 1).isEqualTo(3);
        assertThat(stats.ranked()).isEqualTo(table.size()).isEqualTo(4);
        assertThat(List.of(stats.played(), stats.wins(), stats.draws(), stats.losses(), stats.pointsFor(), stats.pointsAgainst(), stats.matchPoints()))
                .isEqualTo(List.of(row.getPlayed(), row.getWins(), row.getDraws(), row.getLosses(), row.getPointsFor(), row.getPointsAgainst(), row.getPoints()))
                .isEqualTo(List.of(2, 1, 0, 1, 90, 90, 3));
        assertThat(stats.races()).isEqualTo(2);
        assertThat(stats.playoffResult()).as("the winner of the highest round is champion").isEqualTo("Champion");
        assertThat(stats.topDrivers()).containsExactly(top(0, "TSTA" + suffix, 43), top(1, "TSTB" + suffix, 10));
    }

    @Test
    void givenAReplacedTeam_whenReadingTheSuccessorsStats_thenRacesDriversAndPlayoffResultMatchItsStanding() {
        // given
        var successor = successor("Next", "_NXT");
        seasonManagement.replaceTeam(fixture.season().getId(), fixture.homeTeam().getId(), successor.getId(),
                java.time.LocalDate.of(2026, 6, 1));
        service.clearCaches();
        // when
        var inSeason = service.stats(successor.getId().toString(), period());
        var alltime = service.stats(successor.getId().toString(), StatsPeriod.of(null, List.of(season()), false));
        // then
        assertThat(inSeason.played()).as("inherited matches").isEqualTo(2);
        assertThat(alltime.played()).as("inherited matches and the playoff matchup").isEqualTo(3);
        for (var stats : List.of(inSeason, alltime)) {
            assertThat(stats.races()).as("races of the inherited matches").isEqualTo(2);
            assertThat(stats.topDrivers()).as("drivers of the inherited races")
                    .containsExactly(top(0, "TSTA" + suffix, 43), top(1, "TSTB" + suffix, 10));
        }
        assertThat(inSeason.playoffResult()).as("inherited playoff result").isEqualTo("Champion");
        assertThat(alltime.titles()).as("inherited title").isEqualTo(1);
        assertThat(service.champion(fixture.season().getId()).orElseThrow().getId()).as("the champion is the successor").isEqualTo(successor.getId());
        assertThat(service.find(fixture.homeTeam().getId(), StatsPeriod.of(null, List.of(season()), false)))
                .as("the replaced team keeps no alltime row").isEmpty();
    }

    @Test
    void givenARaceWithoutLineup_whenReadingTeamStats_thenTheRegisteredTeamCollectsItsPoints() {
        // given
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            var leader = drivers.findById(driverIds.getFirst()).orElseThrow();
            var rival = drivers.findById(driverIds.get(2)).orElseThrow();
            helper.createSeasonDriver(season, leader, fixture.homeTeam());
            helper.createSeasonDriver(season, rival, fixture.awayTeam());
            var day = helper.createMatchday(season, "T-STT" + suffix + " MD4", 4);
            var race = helper.createRace(day, helper.createMatch(day, fixture.homeTeam(), fixture.awayTeam()));
            for (var driver : List.of(leader, rival)) {
                var result = new RaceResult(race, driver, driver == leader ? 1 : 2, 1, false);
                result.setPointsTotal(driver == leader ? 12 : 9);
                results.save(result);
            }
        });
        service.clearCaches();
        // when
        var home = service.stats(fixture.homeTeam().getId().toString(), period());
        var away = service.stats(fixture.awayTeam().getId().toString(), period());
        // then
        assertThat(home.topDrivers()).as("the leader's points with and without a lineup")
                .containsExactly(top(0, "TSTA" + suffix, 55), top(1, "TSTB" + suffix, 10));
        assertThat(away.topDrivers()).as("the rival's points with and without a lineup")
                .containsExactly(top(2, "TSTC" + suffix, 17));
    }

    @Test
    void givenATeamReplacedTwice_whenReadingTheLastSuccessorsStats_thenItHoldsTheWholeChain() {
        // given
        var middle = successor("Middle", "_MID");
        var last = successor("Last", "_LST");
        seasonManagement.replaceTeam(fixture.season().getId(), fixture.homeTeam().getId(), middle.getId(), java.time.LocalDate.of(2026, 6, 1));
        seasonManagement.replaceTeam(fixture.season().getId(), middle.getId(), last.getId(), java.time.LocalDate.of(2026, 7, 1));
        service.clearCaches();
        // when
        var stats = service.stats(last.getId().toString(), period());
        // then
        assertThat(List.of(stats.played(), stats.races())).as("matches and races of the first team").isEqualTo(List.of(2, 2));
        assertThat(stats.playoffResult()).as("playoff result of the first team").isEqualTo("Champion");
        assertThat(stats.topDrivers()).as("drivers of the first team")
                .containsExactly(top(0, "TSTA" + suffix, 43), top(1, "TSTB" + suffix, 10));
        assertThat(service.find(middle.getId(), period())).as("the team in the middle keeps no row").isEmpty();
    }

    @Test
    void givenSubteam_whenReadingSeasonStats_thenKeepItSeparateWithItsPlayoffRound() {
        // when
        var stats = service.stats(subTeam.getId().toString(), period());
        // then
        assertThat(stats.rank()).isEqualTo(1);
        assertThat(stats.playoffResult()).as("a beaten finalist shows the round label").isEqualTo("Final");
        assertThat(stats.topDrivers()).containsExactly(top(2, "TSTC" + suffix, 25));
    }

    @Test
    void givenParentWithSubteam_whenReadingAlltimeStats_thenRollUpLikeTheAlltimeStandings() {
        // when
        var stats = service.stats(subTeam.getShortName(), StatsPeriod.of(null, List.of(season()), false));
        // then
        var table = tx.execute(status -> standings.calculateAlltimeStandings(List.of(seasons.findById(fixture.season().getId()).orElseThrow())));
        var row = table.stream().filter(standing -> standing.getTeam().getId().equals(fixture.awayTeam().getId())).findFirst().orElseThrow();
        assertThat(stats.teamId()).as("alltime names the parent team").isEqualTo(fixture.awayTeam().getId());
        assertThat(stats.rank()).isEqualTo(table.indexOf(row) + 1);
        assertThat(List.of(stats.played(), stats.wins(), stats.losses(), stats.pointsFor(), stats.pointsAgainst(), stats.matchPoints()))
                .isEqualTo(List.of(row.getPlayed(), row.getWins(), row.getLosses(), row.getPointsFor(), row.getPointsAgainst(), row.getPoints()));
        assertThat(stats.seasons()).isEqualTo(1);
        assertThat(stats.bestResult()).as("first in the table, beaten in the final").isEqualTo("2nd in " + StatsPeriod.StatsSeason.title(season()));
        assertThat(stats.bestPlace()).isEqualTo(2);
        assertThat(stats.shortName()).isEqualTo(fixture.awayTeam().getShortName());
        assertThat(stats.playoffAppearances()).isEqualTo(1);
        assertThat(stats.titles()).isZero();
        assertThat(stats.topDrivers()).containsExactly(top(2, "TSTC" + suffix, 33));
        assertThat(stats.profileSeasonId()).isEqualTo(season().getId());
    }

    @Test
    void givenChampion_whenReadingAlltimeStats_thenCountTheTitle() {
        // when
        var stats = service.stats(fixture.homeTeam().getName(), StatsPeriod.of(null, List.of(season()), false));
        // then
        assertThat(stats.titles()).isEqualTo(1);
        assertThat(service.champion(fixture.season().getId()).orElseThrow().getId()).as("the archive names the same team").isEqualTo(fixture.homeTeam().getId());
        assertThat(stats.playoffAppearances()).isEqualTo(1);
        assertThat(stats.bestResult()).as("third in the table, winner of the final").isEqualTo("1st in " + StatsPeriod.StatsSeason.title(season()));
    }

    @Test
    void givenFinalWithoutADecision_whenReadingAlltimeStats_thenTheRegularRankIsTheBestResult() {
        // given
        UUID finalMatchup = tx.execute(status -> playoffs.findById(playoff).orElseThrow().getRounds().getLast().getMatchups().getFirst().getId());
        playoffService.reopen(finalMatchup, "Test reopened");
        // when
        var stats = service.stats(fixture.homeTeam().getName(), StatsPeriod.of(null, List.of(season()), false));
        // then
        assertThat(stats.bestResult()).isEqualTo("3rd in " + StatsPeriod.StatsSeason.title(season()));
    }

    @Test
    void givenGroupsAndOnlyAFinal_whenReadingFinalPlaces_thenTeamsWithTheSameGroupRankShareAPlace() {
        // given
        putIntoGroupsOfTheirOwn(List.of(fixture.homeTeam(), fixture.awayTeam(), subTeam, parentSub));
        // when / then
        assertThat(finalPlaces()).as("every team leads its own group, two of them play the final").containsOnly(
                java.util.Map.entry(fixture.homeTeam().getId(), 1), java.util.Map.entry(subTeam.getId(), 2),
                java.util.Map.entry(fixture.awayTeam().getId(), 3), java.util.Map.entry(parentSub.getId(), 3));
    }

    @Test
    void givenATeamWithoutAGroup_whenReadingFinalPlaces_thenItsRankInTheWholeTableCounts() {
        // given
        putIntoGroupsOfTheirOwn(List.of(fixture.homeTeam(), fixture.awayTeam(), subTeam));
        // when / then
        assertThat(finalPlaces()).as("second in the whole table, behind the leader of a group").containsOnly(
                java.util.Map.entry(fixture.homeTeam().getId(), 1), java.util.Map.entry(subTeam.getId(), 2),
                java.util.Map.entry(fixture.awayTeam().getId(), 3), java.util.Map.entry(parentSub.getId(), 4));
    }

    private java.util.Map<UUID, Integer> finalPlaces() {
        return service.finalPlaces(StatsPeriod.of(null, List.of(season()), false)).get(fixture.season().getId());
    }

    private void putIntoGroupsOfTheirOwn(List<Team> grouped) {
        tx.executeWithoutResult(status -> {
            var regular = phases.findRegularPhase(fixture.season().getId());
            regular.setLayout(org.ctc.domain.model.PhaseLayout.GROUPS);
            for (var row : phaseTeams.findByPhaseId(regular.getId())) {
                if (grouped.stream().noneMatch(team -> team.getId().equals(row.getTeam().getId()))) continue;
                int index = regular.getGroups().size();
                var group = new org.ctc.domain.model.SeasonPhaseGroup(regular, "Test group " + index, index);
                regular.getGroups().add(group);
                row.setGroup(group);
            }
            // A match counts in the group of its home team, so each team outside the final needs a home match.
            var match = matches.findById(fixture.match().getId()).orElseThrow();
            match.setHomeTeam(fixture.awayTeam());
            match.setAwayTeam(fixture.homeTeam());
        });
    }

    @Test
    void givenParentPlayingOnlyThroughSubteams_whenReadingStats_thenFindItAlltimeWithoutAProfileSeason() {
        // when
        var stats = service.stats(parentOnly.getName(), StatsPeriod.of(null, List.of(season()), false));
        // then
        assertThat(stats.teamId()).isEqualTo(parentOnly.getId());
        assertThat(stats.wins()).isEqualTo(1);
        assertThat(stats.seasons()).isEqualTo(1);
        assertThat(stats.bestResult()).as("second in the table, behind both finalists").isEqualTo("3rd in " + StatsPeriod.StatsSeason.title(season()));
        assertThat(stats.profileSeasonId()).as("the website writes no profile page for a parent without its own standings row").isNull();
        assertThatThrownBy(() -> service.stats(parentOnly.getName(), period())).as("a season answer names the parent without its own row")
                .isInstanceOf(StatsLookupException.class).hasMessage("No results for " + parentOnly.getName() + " in " + org.ctc.domain.stats.StatsPeriod.StatsSeason.title(season()));
    }

    @Test
    void givenSeasonOrWiderScope_whenListingAndReadingThroughTheCommandOptions_thenOfferParentsOnlyOutsideTheSeason() {
        // when
        String seasonId = fixture.season().getId().toString();
        var inSeason = service.choices("T-STT" + suffix, org.ctc.domain.stats.StatsScope.SEASON, seasonId);
        var alltime = service.choices("T-STT" + suffix, org.ctc.domain.stats.StatsScope.ALLTIME, null);
        var stats = service.stats(fixture.homeTeam().getShortName(), org.ctc.domain.stats.StatsScope.SEASON, seasonId);
        // then
        assertThat(inSeason).extracting(org.ctc.domain.stats.StatsChoice::value).as("a season offers its rostered teams only")
                .containsExactlyInAnyOrder(fixture.homeTeam().getId().toString(), fixture.awayTeam().getId().toString(),
                        subTeam.getId().toString(), parentSub.getId().toString());
        assertThat(alltime).extracting(org.ctc.domain.stats.StatsChoice::value).contains(parentOnly.getId().toString());
        assertThat(alltime).extracting(org.ctc.domain.stats.StatsChoice::label)
                .contains(fixture.homeTeam().getName() + " (" + fixture.homeTeam().getShortName() + ")");
        assertThat(stats.rank()).isEqualTo(3);
    }

    @Test
    void givenSubTeam_whenIdentifying_thenReturnItInsteadOfTheParent() {
        // when / then
        assertThat(service.identify(subTeam.getShortName())).isEqualTo(new TeamStatsService.TeamRef(subTeam.getId(), subTeam.getName()));
        assertThat(service.identify(parentOnly.getId().toString()).id()).isEqualTo(parentOnly.getId());
        assertThatThrownBy(() -> service.identify("Test nobody")).isInstanceOf(StatsLookupException.class).hasMessage("No team found");
    }

    @Test
    void givenStoredCard_whenReadingItOutsideATransaction_thenItsTeamAndSeasonAreLoaded() throws Exception {
        // given
        String path = tx.execute(status -> seasons.findById(fixture.season().getId()).orElseThrow().getSeasonTeams().stream()
                .filter(entry -> entry.getTeam().getId().equals(fixture.homeTeam().getId())).map(teamCards::getCardPath).findFirst().orElseThrow());
        var file = java.nio.file.Path.of(uploadDir).toAbsolutePath().normalize().resolve(path.substring("/uploads/".length()));
        java.nio.file.Files.createDirectories(file.getParent());
        try {
            java.nio.file.Files.write(file, new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
            // when
            var card = storedCards.newest(fixture.homeTeam().getId()).orElseThrow();
            // then
            assertThat(card.teamName()).isEqualTo(fixture.homeTeam().getName());
            assertThat(card.seasonTitle()).isEqualTo(fixture.season().title());
            assertThat(storedCards.bySeasonTeam(card.seasonTeamId())).isPresent();
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            java.nio.file.Files.deleteIfExists(file.getParent());
        }
    }

    @Test
    void givenUnknownTeam_whenReadingStats_thenSayNoTeamFound() {
        // when / then
        assertThatThrownBy(() -> service.stats("T-STT-none" + suffix, period())).isInstanceOf(StatsLookupException.class).hasMessage("No team found");
    }

    private Team successor(String name, String shortName) {
        var team = tx.execute(status -> helper.createTeam("T-STT" + suffix + " " + name, "T-STT" + suffix + shortName));
        successorIds.add(team.getId());
        return team;
    }

    private Season season() { return tx.execute(status -> seasons.findById(fixture.season().getId()).orElseThrow()); }

    private StatsPeriod period() {
        var season = season();
        return StatsPeriod.of(season, List.of(season), false);
    }

    private Driver driver(String psn) {
        var driver = helper.createDriver(psn, psn);
        driverIds.add(driver.getId());
        return driver;
    }

    private void scored(Match match, int home, int away) {
        match.setHomeScore(home);
        match.setAwayScore(away);
        matches.save(match);
    }

    private void fielded(Race race, Driver driver, Team team, int position, int points) {
        lineups.save(new RaceLineup(race, driver, team));
        var result = new RaceResult(race, driver, position, position, false);
        result.setPointsTotal(points);
        results.save(result);
    }

    private TeamStats.TopDriver top(int driver, String psnId, int points) {
        return new TeamStats.TopDriver(driverIds.get(driver), psnId, points);
    }
}
