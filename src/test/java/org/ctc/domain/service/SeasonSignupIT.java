package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.ctc.TestHelper;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SignupWindow;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@CtcDevSpringBootContext
@Tag("integration")
class SeasonSignupIT {
    private static final SignupWindow OPEN = new SignupWindow(true, null);
    private static final SignupWindow CLOSED = new SignupWindow(false, null);
    private static final SignupWindow EXPIRED = new SignupWindow(true, Instant.parse("2020-01-31T20:00:00Z"));

    @Autowired SeasonManagementService service;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    private final String prefix = "Test Signup " + UUID.randomUUID().toString().substring(0, 8);
    private final List<UUID> teamIds = new ArrayList<>();
    private Season first;
    private Season second;

    @BeforeEach
    void createSeasons() {
        first = service.save(null, prefix + " A", 2091, 1, "", false);
        second = service.save(null, prefix + " B", 2092, 1, "", false);
    }

    @AfterEach
    void removeSeasons() {
        tx.executeWithoutResult(status -> {
            seasons.findAll().stream().filter(season -> season.getName().startsWith(prefix)).forEach(helper::deleteSeasonCascade);
            seasons.flush();
            teams.deleteAllById(teamIds);
        });
    }

    @Test
    void givenNewSeason_whenReadingItsSignups_thenTheyAreClosed() {
        // when
        var season = reload(first);

        // then
        assertThat(season.isSignupOpen()).isFalse();
        assertThat(season.getSignupClosesAt()).isNull();
        assertThat(season.acceptsSignups(Instant.now())).isFalse();
    }

    @Test
    void givenOpenSeason_whenOpeningAnother_thenItIsRejectedWithTheNameOfTheOpenOneUntilThatCloses() {
        // given
        save(first, new SignupWindow(true, Instant.now().plus(Duration.ofDays(1))));

        // when / then
        assertThatThrownBy(() -> save(second, OPEN)).isInstanceOf(BusinessRuleException.class).hasMessageContaining(first.getName());
        assertThatThrownBy(() -> create(OPEN)).isInstanceOf(BusinessRuleException.class).hasMessageContaining(first.getName());
        assertThat(ownOpenSeasons()).containsExactly(first.getId());
        assertThat(service.getEditFormData(first.getId()).season().isSignupOpen()).isTrue();

        // when
        save(first, CLOSED);
        save(second, OPEN);

        // then
        assertThat(ownOpenSeasons()).containsExactly(second.getId());
    }

    @Test
    void givenSeasonWithPassedClosingTime_whenOpeningAnother_thenBothCanBeSavedButTheFirstCannotReopen() {
        // given
        save(first, EXPIRED);

        // when
        save(second, OPEN);
        save(first, EXPIRED);

        // then
        assertThat(reload(second).acceptsSignups(Instant.now())).isTrue();
        assertThat(reload(first).getSignupClosesAt()).isEqualTo(EXPIRED.closesAt());
        assertThatThrownBy(() -> save(first, new SignupWindow(true, Instant.now().plus(Duration.ofDays(1)))))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining(second.getName());
    }

    @Test
    void givenOpenSeason_whenSavingWithoutSignupSettings_thenTheyStay() {
        // given
        var window = new SignupWindow(true, Instant.parse("2035-07-01T19:00:00Z"));
        save(first, window);

        // when
        save(first, null);
        service.save(first.getId(), first.getName(), 2091, 1, "Renamed", false);

        // then
        assertThat(reload(first).isSignupOpen()).isTrue();
        assertThat(reload(first).getSignupClosesAt()).isEqualTo(window.closesAt());
    }

    @Test
    void givenSeasonOpenedMeanwhile_whenOpeningAnotherContinues_thenOnlyTheFirstSucceeds() throws Exception {
        // when
        var failure = secondAttempt(() -> save(first, OPEN), () -> save(second, OPEN));

        // then
        assertThat(ownOpenSeasons()).containsExactly(first.getId());
        assertThat(failure).isInstanceOf(BusinessRuleException.class).hasMessageContaining(first.getName());
    }

    @Test
    void givenSeasonCreatedOpenMeanwhile_whenCreatingAnotherOpenOneContinues_thenOnlyTheFirstSucceeds() throws Exception {
        // when
        var failure = secondAttempt(() -> create(OPEN), () -> create(OPEN));

        // then
        assertThat(ownOpenSeasons()).hasSize(1);
        assertThat(failure).isInstanceOf(BusinessRuleException.class).hasMessageContaining(prefix + " new");
    }

    @Test
    void givenIdsThatJavaAndSqlSortDifferently_whenLockingAllSeasons_thenTheyAreLockedInTheOrderOfTheOtherWriters() throws Exception {
        // given
        var tail = "000000-0000-4000-8000-" + UUID.randomUUID().toString().substring(24);
        var firstInJava = UUID.fromString("80" + tail);
        var firstInSql = UUID.fromString("10" + tail);
        for (var id : List.of(firstInJava, firstInSql)) {
            jdbc.update("insert into seasons(id,name,season_year,season_number) values(?,?,2094,1)", id, prefix + " " + id);
        }
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var holder = workers.submit(() -> tx.execute(status -> {
                seasons.findByIdForUpdate(firstInJava).orElseThrow();
                held.countDown();
                try {
                    return release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                assertThat(held.await(15, TimeUnit.SECONDS)).isTrue();

                // when
                var allSeasons = workers.submit(() -> save(first, OPEN));
                assertThatThrownBy(() -> allSeasons.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                var other = workers.submit(() -> tx.execute(status -> seasons.findByIdForUpdate(firstInSql).isPresent()));

                // then
                assertThat(other).as("a season later in the order is still free").succeedsWithin(Duration.ofSeconds(1)).isEqualTo(true);
                release.countDown();
                assertThat(holder.get(15, TimeUnit.SECONDS)).isTrue();
                assertThat(allSeasons.get(15, TimeUnit.SECONDS).isSignupOpen()).isTrue();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void givenClosingTimeAtTheEndOfTheAllowedYears_whenSaving_thenItIsStoredAndAnyLaterYearIsRejected() {
        // given
        var latest = Instant.parse("2099-12-31T23:59:00Z");

        // when
        save(first, new SignupWindow(false, latest));

        // then
        assertThat(reload(first).getSignupClosesAt()).isEqualTo(latest);
        for (var outside : List.of("2100-01-01T00:00:00Z", "2019-12-31T23:59:00Z")) {
            assertThatThrownBy(() -> save(first, new SignupWindow(false, Instant.parse(outside))))
                    .isInstanceOf(BusinessRuleException.class).hasMessage("Enter a closing time between 2020 and 2099.");
        }
    }

    @Test
    void givenApprovedSignup_whenRemovingItsTeamAndThenTheSeason_thenTheirRowsFollow() {
        // given
        var signup = UUID.randomUUID();
        var teamId = tx.execute(status -> helper.createTeam(prefix, "T-" + prefix.substring(12)).getId());
        teamIds.add(teamId);
        service.addTeamToSeason(first.getId(), teamId);
        jdbc.update("delete from phase_teams where team_id = ?", teamId);
        var seasonTeam = jdbc.queryForObject("select id from season_teams where team_id = ?", UUID.class, teamId);
        jdbc.update("insert into team_signups(id,season_id,status,name,short_name,submitted_at,season_team_id,created_at,updated_at) "
                + "values(?,?,'APPROVED','Test','T',current_timestamp,?,current_timestamp,current_timestamp)", signup, first.getId(), seasonTeam);
        for (var owner : List.of("signup", "season_team")) {
            jdbc.update("insert into " + (owner.equals("signup") ? "team_signup_people" : "season_team_people") + "(id," + owner
                    + "_id,role,name,created_at,updated_at) values(?,?,'MANAGER','Test',current_timestamp,current_timestamp)",
                    UUID.randomUUID(), owner.equals("signup") ? signup : seasonTeam);
        }

        // when
        service.removeTeamFromSeason(first.getId(), teamId);

        // then
        assertThat(rows("season_team_people where season_team_id = ?", seasonTeam)).isZero();
        assertThat(rows("team_signups where season_team_id is null and id = ?", signup)).as("the signup stays").isEqualTo(1);

        // when
        service.delete(first.getId());

        // then
        assertThat(rows("team_signups where id = ?", signup)).isZero();
        assertThat(rows("team_signup_people where signup_id = ?", signup)).isZero();
    }

    private int rows(String source, UUID id) {
        return jdbc.queryForObject("select count(*) from " + source, Integer.class, id);
    }

    private Season reload(Season season) {
        return seasons.findById(season.getId()).orElseThrow();
    }

    private List<UUID> ownOpenSeasons() {
        return seasons.findBySignupOpenTrue().stream().filter(season -> season.getName().startsWith(prefix)).map(Season::getId).toList();
    }

    private Season save(Season season, SignupWindow signups) {
        return service.save(season.getId(), season.getName(), season.getYear(), 1, "", false, null, null, null, null, null, signups);
    }

    private Season create(SignupWindow signups) {
        return service.save(null, prefix + " new", 2093, 1, "", false, null, null, null, null, null, signups);
    }

    /** Starts the second attempt while the first has not committed, and returns the second one's failure. */
    private Throwable secondAttempt(Callable<?> first, Callable<?> second) throws Exception {
        var saved = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> tx.execute(status -> {
                try {
                    first.call();
                    saved.countDown();
                    return release.await(15, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                assertThat(saved.await(15, TimeUnit.SECONDS)).as("first attempt finished").isTrue();
                var waiting = workers.submit(second);
                assertThatThrownBy(() -> waiting.get(500, TimeUnit.MILLISECONDS))
                        .as("the second attempt waits for the first").isInstanceOf(TimeoutException.class);
                release.countDown();
                assertThat(writer.get(15, TimeUnit.SECONDS)).isTrue();
                try {
                    waiting.get(15, TimeUnit.SECONDS);
                    return null;
                } catch (ExecutionException failure) {
                    return failure.getCause();
                }
            } finally {
                release.countDown();
            }
        }
    }
}
