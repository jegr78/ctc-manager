package org.ctc.dataimport;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.ctc.TestHelper;
import org.ctc.admin.service.HomeSideSwapService;
import org.ctc.dataimport.LobbySettingsImportService.Selection;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TrackRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Saves through a request without a test transaction, so every race commits on its own. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class LobbySettingsImportTransactionIT {

    @MockitoBean private GoogleSheetsService sheets;
    @Autowired private LobbySettingsImportService imports;
    @Autowired private TestHelper helper;
    @Autowired private RaceRepository races;
    @MockitoSpyBean private SeasonRepository seasons;
    @Autowired private HomeSideSwapService swaps;
    @Autowired private EntityManager entityManager;
    @Autowired private TrackRepository tracks;
    @Autowired private TransactionTemplate tx;
    @Autowired private MockMvc mvc;
    private TestHelper.SeasonFixture fixture;
    private UUID secondId;
    private UUID trackId;

    @BeforeEach
    void setUp() throws Exception {
        fixture = helper.createFullSeasonFixture("T-LT" + UUID.randomUUID().toString().substring(0, 4));
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            var track = helper.created(tracks.save(new Track("Test Ring - B Reverse")));
            trackId = track.getId();
            season.getTracks().add(track);
            var match = races.findById(fixture.race().getId()).orElseThrow().getMatch();
            secondId = helper.createRace(match.getMatchday(), match).getId();
        });
        when(sheets.extractSpreadsheetId(anyString())).thenAnswer(call -> call.getArgument(0));
        when(sheets.getSheetNames("two")).thenReturn(List.of("Race 1", "Race 2"));
        when(sheets.readColumns(any(), any(), any())).thenReturn(List.of(LobbySheetTest.rows("CTC - 2025 - MD1 - A vs. B"),
                LobbySheetTest.rows("CTC - 2025 - MD1 - A vs. B", "Tyre Wear Rate|7x")));
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> {
            var season = seasons.findById(fixture.season().getId()).orElseThrow();
            races.findByMatchdaySeasonId(season.getId()).forEach(race -> race.setTrack(null));
            season.getTracks().clear();
        });
        helper.deleteSeasonCascade(fixture.season());
        tracks.deleteById(trackId);
        helper.deleteCreated();
    }

    @Test
    void givenHomeTeamThatMayUseTheTrackOnce_whenSavingBothRaces_thenTheFirstIsStoredAndTheSecondUnchanged() throws Exception {
        // given
        var entries = tx.execute(status -> imports.preview(fixture.season().getId(), "two")).entries();
        var selections = List.of(new Selection("two", "Race 1", entries.get(0).fingerprint(), fixture.race().getId()),
                new Selection("two", "Race 2", entries.get(1).fingerprint(), secondId));

        // when
        var request = post("/admin/import/lobby-settings/save").param("seasonId", fixture.season().getId().toString());
        for (int i = 0; i < 2; i++) {
            request.param("rows[" + i + "].spreadsheetId", "two").param("rows[" + i + "].tab", selections.get(i).tab())
                    .param("rows[" + i + "].fingerprint", selections.get(i).fingerprint()).param("rows[" + i + "].raceId", selections.get(i).raceId().toString());
        }
        @SuppressWarnings("unchecked")
        var outcomes = (List<LobbySettingsImportService.Outcome>) mvc.perform(request).andReturn().getFlashMap().get("outcomes");

        // then
        assertThat(outcomes).extracting(LobbySettingsImportService.Outcome::saved).as(outcomes.toString()).containsExactly(true, false);
        assertThat(outcomes.get(1).message()).contains("has already used");
        tx.executeWithoutResult(status -> {
            assertThat(races.findById(fixture.race().getId()).orElseThrow().getSettings().getTyreWearMultiplier()).isEqualTo(4);
            var second = races.findById(secondId).orElseThrow();
            assertThat(second.getTrack()).isNull();
            assertThat(second.getSettings()).isNull();
        });
    }

    @Test
    void givenASwapWhileTheSheetIsSaved_whenTheRaceIsLocked_thenTheOldSidesDoNotReturn() throws Exception {
        // given
        var entry = tx.execute(status -> imports.preview(fixture.season().getId(), "two")).entries().getFirst();
        var swapped = new AtomicBoolean();
        doAnswer(call -> {
            if (swapped.compareAndSet(false, true)) {
                var swap = Thread.ofVirtual().start(() -> swaps.swapMatch(fixture.match().getId(), fixture.homeTeam().getId()));
                swap.join();
            }
            return Optional.ofNullable(entityManager.find(Season.class, call.getArgument(0), LockModeType.PESSIMISTIC_WRITE));
        }).when(seasons).findByIdForUpdate(any());

        // when
        @SuppressWarnings("unchecked")
        var outcomes = (List<LobbySettingsImportService.Outcome>) mvc.perform(post("/admin/import/lobby-settings/save")
                .param("seasonId", fixture.season().getId().toString()).param("rows[0].spreadsheetId", "two").param("rows[0].tab", "Race 1")
                .param("rows[0].fingerprint", entry.fingerprint()).param("rows[0].raceId", fixture.race().getId().toString()))
                .andReturn().getFlashMap().get("outcomes");

        // then
        assertThat(swapped).isTrue();
        assertThat(outcomes).singleElement().satisfies(outcome -> {
            assertThat(outcome.saved()).isFalse();
            assertThat(outcome.message()).contains(fixture.awayTeam().getShortName() + " is at home now");
        });
        tx.executeWithoutResult(status -> assertThat(races.findById(fixture.race().getId()).orElseThrow().getHomeTeam().getId())
                .isEqualTo(fixture.awayTeam().getId()));
    }

    @Test
    void givenConnectionProblemThatPasses_whenPreviewing_thenTheSheetIsReadAgainOutsideATransaction() throws Exception {
        // given
        var transactions = new java.util.ArrayList<Boolean>();
        when(sheets.getSheetNames("two")).thenAnswer(call -> {
            transactions.add(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            if (transactions.size() == 1) throw new org.ctc.dataimport.exception.TransientGoogleApiException("down", new java.net.ConnectException("refused"));
            return List.of("Race 1", "Race 2");
        });

        // when
        var page = org.jsoup.Jsoup.parse(mvc.perform(post("/admin/import/lobby-settings/preview").param("seasonId", fixture.season().getId().toString())
                .param("links", "two")).andReturn().getResponse().getContentAsString());

        // then
        assertThat(transactions).as("reads inside a transaction").containsExactly(false, false);
        assertThat(page.select("[data-testid=lobby-entry]")).hasSize(2);
        assertThat(page.select("[data-testid=lobby-problems]")).isEmpty();
    }
}
