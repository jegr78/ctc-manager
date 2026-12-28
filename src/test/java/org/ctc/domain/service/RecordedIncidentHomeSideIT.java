package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.admin.dto.DataAuditReport;
import org.ctc.admin.service.DataAuditService;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.admin.service.RecordedIncidentAdminService;
import org.ctc.domain.incidents.PublicRecordedIncident;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService.SeedEntry;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** A recorded incident names teams, not sides, so its race may turn. */
@CtcDevSpringBootContext
@Tag("integration")
class RecordedIncidentHomeSideIT {

    @Autowired RecordedIncidentService service;
    @Autowired RecordedIncidentAdminService pages;
    @Autowired RecordedIncidentPublicReadService publicIncidents;
    @Autowired HomeSideSwapService swaps;
    @Autowired PlayoffService playoffs;
    @Autowired PlayoffSeedingService seeding;
    @Autowired DataAuditService audit;
    @Autowired PlayoffMatchupRepository matchups;
    @Autowired RaceRepository races;
    @Autowired SeasonRepository seasons;
    @Autowired TeamRepository teams;
    @Autowired TestHelper helper;
    @Autowired TransactionTemplate tx;

    private TestHelper.SeasonFixture fixture;
    private Team home;
    private Team away;

    @BeforeEach
    void seed() {
        fixture = helper.createFullSeasonFixture("TRS" + UUID.randomUUID().toString().substring(0, 6));
        home = fixture.homeTeam();
        away = fixture.awayTeam();
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
            seasons.flush();
            teams.deleteAllById(List.of(home.getId(), away.getId()));
        });
    }

    @Test
    void givenRecordedIncident_whenTheMatchIsSwappedByHand_thenTheIncidentKeepsItsTeam() {
        // given
        UUID race = fixture.race().getId();
        record(race);
        assertThat(published().pairing()).isEqualTo(pairing(home, away));

        // when
        swaps.swapMatch(fixture.match().getId(), home.getId());

        // then
        assertThat(homeOf(race)).isEqualTo(away.getId());
        assertThat(pages.forMatch(fixture.match().getId()).recorded()).singleElement()
                .satisfies(row -> assertThat(row.reportingTeam()).isEqualTo(home.getShortName()));
        assertPublished(away, home);
    }

    @Test
    void givenRecordedIncident_whenTheSeedsChangeAndTheMatchupIsSwappedByHand_thenTheIncidentKeepsItsTeam() {
        // given
        var playoff = playoffs.createPlayoff(fixture.season().getId(), "Test final", 2);
        UUID matchup = matchups.findByRoundPlayoffId(playoff.getId()).getFirst().getId();
        seeds(playoff.getId(), matchup, 1, 2);
        UUID race = playoffs.addRaceToMatchup(matchup, null, null, null).getId();
        record(race);
        assertThat(homeOf(race)).isEqualTo(home.getId());

        // when
        var changes = seeds(playoff.getId(), matchup, 2, 1);

        // then
        assertThat(changes.kept()).isEmpty();
        assertThat(changes.turned()).hasSize(1);
        assertThat(homeOf(race)).isEqualTo(away.getId());
        assertThat(pages.forMatchup(matchup).recorded()).singleElement()
                .satisfies(row -> assertThat(row.reportingTeam()).isEqualTo(home.getShortName()));
        assertPublished(away, home);

        // when
        swaps.swapMatchup(matchup, away.getId());

        // then
        assertThat(homeOf(race)).isEqualTo(home.getId());
        assertPublished(home, away);
    }

    private void record(UUID race) {
        service.create(race, home.getId(), RecordedIncidentValues.of("Lap 1", "Test driver", "Test report", null, "Test ruling",
                LocalDate.of(2025, 3, 30), null, null));
    }

    private SideChanges seeds(UUID playoff, UUID matchup, int ofHome, int ofAway) {
        return seeding.saveSeed(playoff, List.of(new SeedEntry(matchup, 1, home.getId(), ofHome), new SeedEntry(matchup, 2, away.getId(), ofAway)));
    }

    private UUID homeOf(UUID race) {
        return tx.execute(status -> races.findById(race).orElseThrow().getHomeTeam().getId());
    }

    private PublicRecordedIncident published() {
        var all = publicIncidents.forSeason(fixture.season().getId());
        assertThat(all).hasSize(1);
        return all.getFirst();
    }

    private void assertPublished(Team first, Team second) {
        assertThat(published().pairing()).isEqualTo(pairing(first, second));
        assertThat(published().reportingTeam()).isEqualTo(home.getName());
        assertThat(audit.audit().sections()).flatExtracting(DataAuditReport.Section::findings).extracting(DataAuditFinding::subject)
                .noneMatch(subject -> subject.contains(published().id().toString()));
    }

    private static String pairing(Team first, Team second) {
        return first.getShortName() + " vs " + second.getShortName();
    }
}
