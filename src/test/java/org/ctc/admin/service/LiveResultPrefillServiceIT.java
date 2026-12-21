package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ctc.TestHelper;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.racecast.RacecastQualifyingMemory;
import org.ctc.racecast.RacecastReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class LiveResultPrefillServiceIT {

    @Autowired LiveResultPrefillService prefill;
    @Autowired LiveTelemetryMemory telemetry;
    @Autowired RacecastQualifyingMemory qualifying;
    @Autowired RaceRepository races;
    @Autowired RaceLineupRepository lineups;
    @Autowired TestHelper helper;
    @Autowired MockMvc mockMvc;
    @PersistenceContext EntityManager entityManager;

    RacecastReference reference;
    Race race;
    Driver home1;
    Driver home2;
    Driver away1;
    String homeShort;

    @BeforeEach
    void pairing() {
        var fixture = helper.createFullSeasonFixture("Test_LivePrefill");
        reference = RacecastReference.match(fixture.match().getId());
        homeShort = fixture.homeTeam().getShortName();
        race = fixture.race();
        race.setDateTime(Instant.parse("2026-12-01T20:00:00Z"));
        races.save(race);
        fixture.match().getRaces().add(race);
        home1 = helper.createDriver("Test_LivePrefill_H1", "H1");
        home2 = helper.createDriver("Test_LivePrefill_H2", "H2");
        away1 = helper.createDriver("Test_LivePrefill_A1", "A1");
        lineups.save(new RaceLineup(race, home1, fixture.homeTeam()));
        lineups.save(new RaceLineup(race, home2, fixture.homeTeam()));
        lineups.save(new RaceLineup(race, away1, fixture.awayTeam()));
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void givenLiveState_whenPrefilling_thenEditorRowsCarryLivePositionsQualiAndFastestLap() {
        // given
        qualifying.remember(reference.value(), race.getId(), Map.of(away1.getId(), 1, home1.getId(), 2, home2.getId(), 3));
        telemetry.remember(race.getId(), Map.of(home1.getId(), 1, away1.getId(), 2, home2.getId(), 3), Set.of(), true, away1.getId());
        var editor = new ArrayList<>(List.of(row(home1, homeShort), row(home2, homeShort)));

        // when
        var result = prefill.prefill(race.getId(), editor);

        // then
        assertThat(result).isPresent();
        assertThat(result.get().rows())
                .extracting(RaceResultForm::getDriverPsnId, RaceResultForm::getPosition, RaceResultForm::getQualiPosition,
                        RaceResultForm::isFastestLap)
                .as("live positions, qualifying and fastest lap land in the editor, the missing lineup driver gets a row")
                .containsExactlyInAnyOrder(
                        tuple("Test_LivePrefill_H1", 1, 2, false),
                        tuple("Test_LivePrefill_A1", 2, 1, true),
                        tuple("Test_LivePrefill_H2", 3, 3, false));
        assertThat(result.get().notes()).as("every driver is placed").isEmpty();
    }

    @Test
    void givenUnplacedDriver_whenPrefilling_thenNoteNamesDriver() {
        // given
        telemetry.remember(race.getId(), Map.of(home1.getId(), 1), Set.of(), false, null);
        var editor = new ArrayList<>(List.of(row(home1, homeShort), row(home2, homeShort)));
        editor.get(1).setPosition(5);

        // when
        var result = prefill.prefill(race.getId(), editor).orElseThrow();

        // then
        assertThat(result.rows()).filteredOn(r -> "Test_LivePrefill_H2".equals(r.getDriverPsnId()))
                .extracting(RaceResultForm::getPosition).as("the unplaced driver keeps a row at position 0").containsExactly(0);
        assertThat(result.notes()).contains("Test_LivePrefill_H2 has no live position.");
    }

    @Test
    void givenNoLiveState_whenOpeningEditorWithLive_thenErrorMessage() throws Exception {
        // when
        mockMvc.perform(get("/admin/races/" + race.getId() + "/results").param("live", "true"))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attribute("errorMessage", "There are no live positions for this race."));
    }

    @Test
    void givenLiveState_whenOpeningEditorWithLive_thenEditorIsPrefilled() throws Exception {
        // given
        telemetry.remember(race.getId(), Map.of(home1.getId(), 1, home2.getId(), 2, away1.getId(), 3), Set.of(), false, null);

        // when
        mockMvc.perform(get("/admin/races/" + race.getId() + "/results").param("live", "true"))
                // then
                .andExpect(status().isOk())
                .andExpect(model().attribute("livePrefill", true))
                .andExpect(model().attributeDoesNotExist("errorMessage"));
    }

    private static RaceResultForm row(Driver driver, String team) {
        var row = new RaceResultForm();
        row.setDriverId(driver.getId());
        row.setDriverPsnId(driver.getPsnId());
        row.setTeamShortName(team);
        return row;
    }
}
