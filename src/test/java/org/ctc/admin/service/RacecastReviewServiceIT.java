package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.RacecastLiveService;
import org.ctc.racecast.RacecastReference;
import org.ctc.racecast.RacecastResultService;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastReviewServiceIT {

    @Autowired RacecastReviewService reviews;
    @Autowired RacecastResultService results;
    @Autowired RacecastLiveService live;
    @Autowired RacecastResultDraftRepository drafts;
    @Autowired RaceService raceService;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceRepository races;
    @PersistenceContext EntityManager entityManager;

    String ref;
    Race leg;

    @BeforeEach
    void givenPairingWithLineup() {
        var fixture = helper.createFullSeasonFixture("Test_RcReview");
        leg = fixture.race();
        fixture.match().getRaces().add(leg);
        ref = RacecastReference.match(fixture.match().getId()).value();
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcReview_H1", "H1"), fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcReview_H2", "H2"), fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcReview_A1", "A1"), fixture.awayTeam()));
        helper.createDriver("Test_RcReview_Outsider", "Outsider");
        entityManager.flush();
        entityManager.clear();
        leg = races.findById(leg.getId()).orElseThrow();
    }

    @Test
    void givenDraftAfterQualifying_whenPrefilling_thenFillLineupRowsAndListWhatNeedsAttention() {
        // given
        qualifying("Test_RcReview_H2", "Test_RcReview_H1", "Test_RcReview_A1");
        results.receive(new ResultBody(1, ref, leg.getId().toString(), "Spa", null,
                new ResultBody.Lap("h1"), List.of(row(1, "h1", "Test_RcReview_H1"), row(2, "o", "Test_RcReview_Outsider"),
                row(3, "x", "Test_RcReview_H2x"), row(4, "h2", "Test_RcReview_H2"))));
        var rows = formRows("Test_RcReview_H1", "Test_RcReview_H2", "Test_RcReview_A1");

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.rows()).extracting(RaceResultForm::getPosition).as("positions of matched lineup drivers; none for A1")
                .containsExactly(1, 4, 0);
        assertThat(prefill.rows()).extracting(RaceResultForm::getQualiPosition).as("qualifying from the remembered order")
                .containsExactly(2, 1, 3);
        assertThat(prefill.rows()).extracting(RaceResultForm::isFastestLap).containsExactly(true, false, false);
        assertThat(prefill.notes()).containsExactly(
                "P2 Test_RcReview_Outsider is not in this race's lineup.",
                "P3 Test_RcReview_H2x matches no driver. Similar: Test_RcReview_H2. Add the name as an alias and reload.",
                "Test_RcReview_A1 has no position in the classification.");
    }

    @Test
    void givenDriverSavedAsDns_whenTheDraftPlacesHim_thenHeFinishedAndTheReviewSaysSo() {
        // given
        qualifying("Test_RcReview_H1");
        results.receive(body(row(5, "h1", "Test_RcReview_H1")));
        var rows = formRows("Test_RcReview_H1");
        rows.getFirst().setOutcome(org.ctc.domain.model.RaceOutcome.DNS);

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.rows().getFirst().getOutcome()).isEqualTo(org.ctc.domain.model.RaceOutcome.FINISHED);
        assertThat(prefill.rows().getFirst().getPosition()).isEqualTo(5);
        assertThat(prefill.notes()).contains("Test_RcReview_H1 was saved as DNS and is now placed P5.");
    }

    @Test
    void givenDraftWithoutQualifyingOrderOnALegWithoutResults_whenPrefilling_thenClearTheEditorsPlaceholderQualifying() {
        // given
        results.receive(body(row(1, "h1", "Test_RcReview_H1"), row(2, "a1", "Test_RcReview_A1")));
        var rows = formRows("Test_RcReview_H1", "Test_RcReview_A1");

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.rows()).extracting(RaceResultForm::getQualiPosition)
                .as("the editor's team-order placeholders are no qualifying result, the admin enters it").containsExactly(0, 0);
        assertThat(prefill.notes()).containsExactly("racecast sent no qualifying order for this race. Enter the qualifying positions.");
    }

    @Test
    void givenDraftWithoutQualifyingOrderOnALegWithResults_whenPrefilling_thenKeepTheStoredQualifying() {
        // given
        raceService.saveResults(leg.getId(), List.of(saved("Test_RcReview_H1", 1, 2), saved("Test_RcReview_A1", 2, 1)));
        results.receive(body(row(1, "a1", "Test_RcReview_A1"), row(2, "h1", "Test_RcReview_H1")));
        var rows = formRows("Test_RcReview_H1", "Test_RcReview_A1");
        rows.get(0).setQualiPosition(2);
        rows.get(1).setQualiPosition(1);

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.rows()).extracting(RaceResultForm::getQualiPosition)
                .as("stored qualifying positions are a result and stay").containsExactly(2, 1);
        assertThat(prefill.rows()).extracting(RaceResultForm::getPosition).containsExactly(2, 1);
    }

    @Test
    void givenDriverMissingFromTheQualifyingOrder_whenPrefilling_thenClearHisQualifyingAndNameHim() {
        // given
        qualifying("Test_RcReview_H1", "Test_RcReview_H2");
        results.receive(body(row(1, "h1", "Test_RcReview_H1"), row(2, "h2", "Test_RcReview_H2"), row(3, "a1", "Test_RcReview_A1")));
        var rows = formRows("Test_RcReview_H1", "Test_RcReview_H2", "Test_RcReview_A1");

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.rows()).extracting(RaceResultForm::getQualiPosition).containsExactly(1, 2, 0);
        assertThat(prefill.notes()).containsExactly("Test_RcReview_A1 has no qualifying position from racecast. Enter it.");
    }

    @Test
    void givenLegWithResultsWithoutALineupDriver_whenPrefilling_thenAddHisRowInsteadOfCallingHimOutsideTheLineup() {
        // given
        lineups.findByRaceIdAndDriverId(leg.getId(), driverId("Test_RcReview_H2")).orElseThrow().setPsnId("Test_RcReview_H2_Former");
        raceService.saveResults(leg.getId(), List.of(saved("Test_RcReview_H1", 1, 1), saved("Test_RcReview_A1", 2, 2)));
        qualifying("Test_RcReview_H2", "Test_RcReview_A1", "Test_RcReview_H1");
        results.receive(body(row(1, "h2", "Test_RcReview_H2"), row(2, "a1", "Test_RcReview_A1"), row(3, "h1", "Test_RcReview_H1")));
        var rows = formRows("Test_RcReview_H1", "Test_RcReview_A1");

        // when
        var prefill = prefill(rows);

        // then
        assertThat(prefill.notes()).as("H2 is in the lineup, only missing from the stored results").isEmpty();
        assertThat(prefill.rows()).extracting(RaceResultForm::getDriverPsnId)
                .containsExactly("Test_RcReview_H1", "Test_RcReview_A1", "Test_RcReview_H2_Former");
        var added = prefill.rows().get(2);
        assertThat(added.getPosition()).isEqualTo(1);
        assertThat(added.getQualiPosition()).isEqualTo(1);
        assertThat(added.getTeamShortName()).as("the lineup's team").isEqualTo(leg.getHomeTeam().getShortName());
    }

    @Test
    void givenDraftOfAnotherRaceOrNoneOpen_whenPrefilling_thenNothing() {
        // given
        results.receive(body(row(1, "h1", "Test_RcReview_H1")));

        // when / then
        assertThat(reviews.prefill(leg.getId(), UUID.randomUUID(), formRows("Test_RcReview_H1"))).isEmpty();
        assertThat(reviews.prefill(UUID.randomUUID(), draftId(), formRows("Test_RcReview_H1"))).isEmpty();
    }

    private RacecastReviewService.Prefill prefill(List<RaceResultForm> rows) {
        return reviews.prefill(leg.getId(), draftId(), rows).orElseThrow();
    }

    private UUID draftId() {
        return drafts.findByRaceId(leg.getId()).orElseThrow().getId();
    }

    private void qualifying(String... psnIds) {
        var rows = new ArrayList<LiveState.Row>();
        for (int i = 0; i < psnIds.length; i++) rows.add(new LiveState.Row(i + 1, "q" + i, psnIds[i], null, null));
        live.live(new LiveState(1, ref, leg.getId().toString(), "qualifying", rows, null));
    }

    private ResultBody body(ResultBody.Row... rows) {
        return new ResultBody(1, ref, leg.getId().toString(), null, null, null, List.of(rows));
    }

    private static ResultBody.Row row(int pos, String entry, String driver) {
        return new ResultBody.Row(pos, entry, driver, null, true, "finished");
    }

    private List<RaceResultForm> formRows(String... psnIds) {
        return new ArrayList<>(java.util.Arrays.stream(psnIds).map(psnId -> {
            var form = new RaceResultForm();
            form.setDriverId(driverId(psnId));
            form.setDriverPsnId(psnId);
            form.setPosition(9);
            form.setQualiPosition(9);
            return form;
        }).toList());
    }

    private RaceService.RaceResultData saved(String psnId, int position, int quali) {
        return new RaceService.RaceResultData(driverId(psnId), psnId, null, position, quali, false);
    }

    private UUID driverId(String psnId) {
        return lineups.findByRaceId(leg.getId()).stream().filter(l -> l.getDriver().getPsnId().equals(psnId))
                .findFirst().orElseThrow().getDriver().getId();
    }
}
