package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.RosterRequestFilter;
import org.ctc.admin.service.MatchdayPickAdminService;
import org.ctc.admin.service.RosterRequestAdminService;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.MatchdayPick;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/** Each page or ranking runs the same number of SQL statements for one matchday and for four. */
@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class ListQueryCountIT {

    @Autowired DriverRankingService rankings;
    @Autowired StandingsService standings;
    @Autowired RaceService raceService;
    @Autowired TeamManagementService teamService;
    @Autowired MatchdayPickAdminService pickReview;
    @Autowired RosterRequestAdminService rosterRequests;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired SeasonPhaseRepository phases;
    @Autowired PhaseTeamRepository places;
    @Autowired MatchdayPickRepository picks;
    @Autowired CarRepository cars;
    @Autowired TrackRepository tracks;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;

    TestHelper.SeasonFixture fixture;
    UUID phaseId;
    int matchdays;

    @BeforeEach
    void season() {
        fixture = helper.createFullSeasonFixture("T-QC");
        phaseId = phases.findBySeasonIdAndPhaseType(fixture.season().getId(), PhaseType.REGULAR).orElseThrow().getId();
        addMatchday();
    }

    @Test
    void givenMoreMatchdays_whenRankingAllDrivers_thenTheStatementCountStays() {
        assertConstantStatements("alltime ranking", () -> read(rankings.calculateAlltimeRanking()));
    }

    @Test
    void givenMoreMatchdays_whenRankingTheDriversOfSeasons_thenTheStatementCountStays() {
        assertConstantStatements("alltime ranking of chosen seasons",
                () -> read(rankings.calculateAlltimeRanking(List.of(fixture.season().getId()))));
    }

    @Test
    void givenMoreMatchdays_whenRankingAPhase_thenTheStatementCountStays() {
        assertConstantStatements("phase ranking", () -> read(rankings.calculateRankingForPhase(phaseId)));
    }

    @Test
    void givenMoreMatchdays_whenRankingASeason_thenTheStatementCountStays() {
        assertConstantStatements("season ranking",
                () -> read(rankings.aggregateAcrossPhases(List.of(phaseId), fixture.season().getId())));
    }

    @Test
    void givenMoreTeamsAndMatches_whenReadingASwissTable_thenTheStatementCountStays() {
        // given
        phases.findById(phaseId).orElseThrow().setFormat(SeasonFormat.SWISS);
        playBetweenNewTeams(1);
        Runnable read = () -> assertThat(standings.officialStandings(phaseId, null)).as("teams with a result")
                .hasSizeGreaterThanOrEqualTo(2).allMatch(row -> row.getTeam().getShortName() != null);
        long before = statementsOf(read);

        // when
        for (int number = 2; number <= 4; number++) playBetweenNewTeams(number);

        // then
        assertThat(standings.officialStandings(phaseId, null)).as("teams of the larger table").hasSize(8);
        assertThat(statementsOf(read)).as("SQL statements of the Swiss table after six more teams").isEqualTo(before);
    }

    @Test
    void givenMoreMatchdays_whenListingRaces_thenTheStatementCountStays() {
        assertConstantStatements("race list of all seasons", () -> read(raceService.getRaceListData(null, null)));
        assertConstantStatements("race list of a season",
                () -> read(raceService.getRaceListData(null, fixture.season().getId())));
    }

    @Test
    void givenMoreMatchdays_whenLoadingATeam_thenTheStatementCountStays() {
        assertConstantStatements("team page", () -> teamService.getTeamDetailData(fixture.homeTeam().getId())
                .seasonDriverGroups().forEach(group -> group.driversByTeam().values().forEach(
                        drivers -> assertThat(drivers).as("fielded drivers").hasSize(matchdays).allMatch(d -> d.getPsnId() != null))));
    }

    @Test
    void givenMoreMatchdays_whenReviewingPicks_thenTheStatementCountStays() {
        assertConstantStatements("pick review of all seasons", () -> assertThat(pickReview.overview(null, null, null).rows())
                .as("the open legs with and without a pick and the second leg of a started match")
                .filteredOn(row -> row.seasonId().equals(fixture.season().getId())).hasSize(3 * matchdays));
        assertConstantStatements("pick review of a season", () -> assertThat(
                pickReview.overview(fixture.season().getId(), null, null).rows()).hasSize(3 * matchdays));
    }

    @Test
    void givenMoreDecidedRosterRequests_whenListingThem_thenTheStatementCountStays() {
        // given
        for (int number = 1; number <= 11; number++) requestRosterChanges(number);
        Runnable oneSeason = () -> assertThat(rosterRequests.overview(RosterRequestFilter.ofSeason(fixture.season().getId())).decided()).hasSize(10);
        Runnable allSeasons = () -> assertThat(rosterRequests.overview(RosterRequestFilter.ofSeason(null)).decided()).hasSize(10);
        long season = statementsOf(oneSeason);
        long all = statementsOf(allSeasons);

        // when
        for (int number = 12; number <= 31; number++) requestRosterChanges(number);

        // then
        assertThat(statementsOf(oneSeason)).as("SQL statements for the requests of a season").isEqualTo(season);
        assertThat(statementsOf(allSeasons)).as("SQL statements for the requests of all seasons").isEqualTo(all);
    }

    @Test
    void givenMoreOpenRequestsForNewDrivers_whenListingThem_thenOnlyTheirNamesAreLookedUpAgain() {
        // given
        var names = List.of("Xylophone_1", "Quagmire_2", "Bumblebee_3", "Jackdaw_4");
        requestNewDriver(names.getFirst());
        Runnable read = () -> assertThat(rosterRequests.overview(RosterRequestFilter.ofSeason(fixture.season().getId())).groups().getFirst().items())
                .isNotEmpty().allMatch(item -> item.newDriver() && !item.choiceRequired());
        long before = statementsOf(read);

        // when
        names.subList(1, 4).forEach(this::requestNewDriver);

        // then
        assertThat(statementsOf(read) - before)
                .as("PSN ID, PSN ID ignoring case and alias, twice for each of three more requests, but drivers and teams once").isEqualTo(3 * 6);
    }

    private void requestNewDriver(String psnId) {
        var request = rosterRequest(fixture.homeTeam());
        request.setPsnId(psnId);
        entityManager.persist(request);
    }

    private void requestRosterChanges(int number) {
        var request = rosterRequest(helper.createTeam("T-QC roster " + number, "T-QC-R" + number));
        request.setDriver(driver("roster", number));
        request.setStatus(RosterRequestStatus.APPROVED);
        request.setDecidedBy("test-admin");
        request.setDecidedAt(Instant.parse("2027-02-02T18:00:00Z"));
        entityManager.persist(request);
    }

    private RosterRequest rosterRequest(Team team) {
        var request = new RosterRequest();
        request.setSeason(fixture.season());
        request.setTeam(team);
        request.setKind(RosterRequestKind.ADD);
        request.setBatchId(UUID.randomUUID());
        request.setChannelId("200000000000000031");
        request.setSubmittedBy("300000000000000031");
        request.setSubmittedAt(Instant.parse("2027-02-01T18:00:00Z"));
        return request;
    }

    private void assertConstantStatements(String page, Runnable read) {
        long before = statementsOf(read);
        for (int i = 0; i < 3; i++) addMatchday();
        assertThat(statementsOf(read)).as("SQL statements of the %s after three more matchdays", page).isEqualTo(before);
    }

    private void playBetweenNewTeams(int number) {
        var phase = phases.findById(phaseId).orElseThrow();
        var home = helper.createTeam("T-QC home " + number, "T-QC-H" + number);
        var away = helper.createTeam("T-QC away " + number, "T-QC-A" + number);
        places.saveAll(List.of(new PhaseTeam(phase, home), new PhaseTeam(phase, away)));
        var match = helper.createMatch(helper.createMatchday(fixture.season(), "T-QC Swiss " + number, 50 + number), home, away);
        match.setHomeScore(60);
        match.setAwayScore(50);
    }

    private long statementsOf(Runnable read) {
        entityManager.flush();
        entityManager.clear();
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        try {
            statistics.clear();
            read.run();
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false);
        }
    }

    private static void read(List<DriverRankingService.DriverRanking> rows) {
        assertThat(rows).as("ranked drivers").isNotEmpty();
        rows.forEach(row -> assertThat(row.getBestPositionLabel()).isNotNull());
        assertThat(rows).filteredOn(row -> row.getDriver().getPsnId().startsWith("T-QC-guest"))
                .as("guests").isNotEmpty().allMatch(row -> row.isHasGuestAppearance() && row.getTeam().getShortName().equals("T-QC_AWY"));
    }

    private void read(RaceService.RaceListData data) {
        data.races().forEach(race -> {
            assertThat(race.getMatchday().getSeason().getDisplayLabel()).isNotNull();
            assertThat(race.getHomeTeam() == null ? "" : race.getHomeTeam().getShortName()).isNotNull();
            assertThat(race.getAwayTeam() == null ? "" : race.getAwayTeam().getShortName()).isNotNull();
            assertThat(race.getTrack() == null ? "" : race.getTrack().getName()).isNotNull();
            assertThat(race.getCar() == null ? "" : race.getCar().getDisplayName()).isNotNull();
        });
        assertThat(data.races().stream().filter(race -> race.getMatchday().getSeason().getId().equals(fixture.season().getId()))
                .map(race -> data.raceScores().get(race.getId())).filter(java.util.Objects::nonNull).toList())
                .as("scored legs: per matchday one with results and one quick score").hasSize(2 * matchdays)
                .contains(new int[]{20, 17}, new int[]{7, 5});
    }

    /** One leg with results and a guest, its open second leg, one quick score and two open legs of which one has a pick. */
    private void addMatchday() {
        int number = ++matchdays;
        var home = driver("home", number);
        helper.createSeasonDriver(fixture.season(), home, fixture.homeTeam());
        var guest = driver("guest", number);
        var scored = leg(number, "scored");
        lineups.save(new RaceLineup(scored, home, fixture.homeTeam()));
        lineups.save(new RaceLineup(scored, guest, fixture.awayTeam(), true));
        scored.getResults().add(result(scored, home, 1, 20));
        scored.getResults().add(result(scored, guest, 2, 17));
        races.save(scored);
        scored.getMatch().setHomeScore(20);
        scored.getMatch().setAwayScore(17);
        scored.getMatchday().setPicksOpen(true);
        withSetup(helper.createRace(scored.getMatchday(), scored.getMatch()), "second leg " + number);
        var quick = leg(number, "quick").getMatch();
        quick.setHomeScore(7);
        quick.setAwayScore(5);
        quick.getMatchday().setPicksOpen(true);
        leg(number, "open").getMatchday().setPicksOpen(true);
        var picked = leg(number, "picked");
        picks.save(new MatchdayPick(picked, fixture.season(), fixture.homeTeam()));
    }

    private Race leg(int number, String kind) {
        var matchday = helper.createMatchday(fixture.season(), "T-QC " + kind + " " + number, 10 + number);
        var race = helper.createRace(matchday, helper.createMatch(matchday, fixture.homeTeam(), fixture.awayTeam()));
        return withSetup(race, kind + " " + number);
    }

    private Race withSetup(Race race, String name) {
        race.setSettings(helper.completeRaceSettings(race));
        race.setTrack(tracks.save(new Track("T-QC track " + name)));
        race.setCar(cars.save(new Car("T-QC", name)));
        return races.save(race);
    }

    private Driver driver(String role, int number) {
        return helper.createDriver("T-QC-" + role + "-" + number, "T-QC " + role + " " + number);
    }

    private static RaceResult result(Race race, Driver driver, int position, int points) {
        var result = new RaceResult(race, driver, position, position, false);
        result.setPointsRace(points);
        result.setPointsTotal(points);
        return result;
    }
}
