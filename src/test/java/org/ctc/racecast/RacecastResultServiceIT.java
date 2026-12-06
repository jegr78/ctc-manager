package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.dto.RaceResultForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.RaceService;
import org.ctc.racecast.api.LiveState;
import org.ctc.racecast.api.ResultBody;
import org.ctc.racecast.model.RacecastDraftStatus;
import org.ctc.racecast.repository.RacecastResultDraftRepository;
import org.ctc.racecast.web.UnknownReferenceException;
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
class RacecastResultServiceIT {

    @Autowired RacecastResultService results;
    @Autowired RacecastLiveService live;
    @Autowired RacecastResultDraftRepository drafts;
    @Autowired TestHelper helper;
    @Autowired RaceLineupRepository lineups;
    @Autowired RaceRepository races;
    @PersistenceContext EntityManager entityManager;

    String ref;
    Race leg;

    @BeforeEach
    void pairing() {
        var fixture = helper.createFullSeasonFixture("Test_RcResult");
        leg = fixture.race();
        fixture.match().getRaces().add(leg);
        ref = RacecastReference.match(fixture.match().getId()).value();
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcResult_H1", "H1"), fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcResult_H2", "H2"), fixture.homeTeam()));
        lineups.save(new RaceLineup(leg, helper.createDriver("Test_RcResult_A1", "A1"), fixture.awayTeam()));
        helper.createDriver("Test_RcResult_Outsider", "Outsider");
        entityManager.flush();
        entityManager.clear();
        leg = races.findById(leg.getId()).orElseThrow();
    }

    @Test
    void givenClassificationWithUnmatchedName_whenReceiving_thenStorePendingDraftAndWriteNoResult() {
        // when
        var status = results.receive(body(row(1, "a1", "Test_RcResult_A1"), row(2, "x", "Nobody Known"),
                row(3, "h1", "Test_RcResult_H1")));

        // then
        assertThat(status.status()).isEqualTo("pending");
        assertThat(status.message()).as("unmatched names are reported, never guessed").isEqualTo("1 driver not matched: Nobody Known");
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        assertThat(draft.getStatus()).isEqualTo(RacecastDraftStatus.OPEN);
        assertThat(races.findById(leg.getId()).orElseThrow().getResults()).as("nothing is written before confirmation").isEmpty();
    }

    @Test
    void givenResend_whenReceiving_thenReplaceTheDraftAndRaiseItsRevision() {
        // given
        results.receive(body(row(1, "a1", "Test_RcResult_A1")));

        // when
        var status = results.receive(body(row(1, "h1", "Test_RcResult_H1"), row(2, "a1", "Test_RcResult_A1")));

        // then
        assertThat(status.message()).isEqualTo("Waiting for review");
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        assertThat(draft.getRevision()).as("a resend replaces the draft").isEqualTo(2);
        assertThat(drafts.count()).isEqualTo(drafts.findAll().stream().map(d -> d.getRaceId()).distinct().count());
        assertThat(results.status(ref, leg.getId().toString())).contains(status);
    }

    @Test
    void givenUnknownPairOrRaceOutsideThePairing_whenReceivingOrAsking_thenUnknownReference() {
        // when / then
        assertThat(results.status(ref, UUID.randomUUID().toString())).as("no draft for an unknown race").isEmpty();
        assertThat(results.status(ref, leg.getId().toString())).as("no draft before a send").isEmpty();
        var foreign = new ResultBody(1, ref, UUID.randomUUID().toString(), null, null, null, List.of());
        assertThatThrownBy(() -> results.receive(foreign)).isInstanceOf(UnknownReferenceException.class);
    }

    @Test
    void givenDraftAfterQualifying_whenReviewing_thenPrefillLineupRowsAndListWhatNeedsAttention() {
        // given
        live.live(new LiveState(1, ref, leg.getId().toString(), "qualifying", List.of(
                new LiveState.Row(1, "h2", "Test_RcResult_H2"), new LiveState.Row(2, "h1", "Test_RcResult_H1")), null));
        results.receive(new ResultBody(1, ref, leg.getId().toString(), "Spa", null,
                new ResultBody.Lap("h1"), List.of(row(1, "h1", "Test_RcResult_H1"), row(2, "o", "Test_RcResult_Outsider"),
                row(3, "x", "Test_RcResult_H2x"), row(4, "h2", "Test_RcResult_H2"))));
        var rows = formRows("Test_RcResult_H1", "Test_RcResult_H2", "Test_RcResult_A1");

        // when
        var notes = results.review(leg.getId()).orElseThrow().applyTo(rows);

        // then
        assertThat(rows).extracting(RaceResultForm::getPosition).as("positions of matched lineup drivers; none for A1")
                .containsExactly(1, 4, 0);
        assertThat(rows).extracting(RaceResultForm::getQualiPosition).as("qualifying from the remembered order")
                .containsExactly(2, 1, 0);
        assertThat(rows).extracting(RaceResultForm::isFastestLap).containsExactly(true, false, false);
        assertThat(notes).containsExactly(
                "P2 Test_RcResult_Outsider is not in this leg's lineup.",
                "P3 Test_RcResult_H2x matches no driver. Similar: Test_RcResult_H2. Add the name as an alias and reload.",
                "Test_RcResult_A1 has no position in the classification.");
    }

    @Test
    void givenDraftWithoutQualifyingOrder_whenReviewing_thenKeepTheEditorQualifyingAndSaySo() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1"), row(2, "a1", "Test_RcResult_A1")));
        var rows = formRows("Test_RcResult_H1", "Test_RcResult_A1");

        // when
        var notes = results.review(leg.getId()).orElseThrow().applyTo(rows);

        // then
        assertThat(rows).extracting(RaceResultForm::getQualiPosition)
                .as("a draft without a qualifying order leaves the editor's qualifying positions alone").containsExactly(9, 9);
        assertThat(notes).containsExactly("racecast sent no qualifying order for this leg. Enter the qualifying positions.");
    }

    @Test
    void givenReviewedDraft_whenConfirming_thenSaveTheLegAndMarkTheDraftConfirmed() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1"), row(2, "a1", "Test_RcResult_A1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        var data = List.of(saved("Test_RcResult_H1", 1, 1), saved("Test_RcResult_A1", 2, 2));

        // when
        results.confirm(leg.getId(), draft.getId(), draft.getRevision(), data);

        // then
        assertThat(drafts.findById(draft.getId()).orElseThrow().getStatus()).isEqualTo(RacecastDraftStatus.CONFIRMED);
        assertThat(races.findById(leg.getId()).orElseThrow().getResults()).hasSize(2);
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().status())
                .as("racecast sees the result as stored").isEqualTo("stored");
    }

    @Test
    void givenDraftReplacedDuringReview_whenConfirmingTheOldRevision_thenRejectWithoutSaving() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        int reviewed = draft.getRevision();
        results.receive(body(row(1, "a1", "Test_RcResult_A1")));
        var data = List.of(saved("Test_RcResult_H1", 1, 1));

        // when / then
        assertThatThrownBy(() -> results.confirm(leg.getId(), draft.getId(), reviewed, data))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed");
        assertThat(races.findById(leg.getId()).orElseThrow().getResults()).as("a stale review saves nothing").isEmpty();
    }

    @Test
    void givenOversizedBody_whenReceiving_thenRejectWithoutADraft() {
        // given
        var tooMany = java.util.stream.IntStream.rangeClosed(1, 65).mapToObj(pos -> row(pos, "e" + pos, "D" + pos))
                .toArray(ResultBody.Row[]::new);
        var longEntry = new ResultBody(1, ref, leg.getId().toString(), null, null, new ResultBody.Lap("e".repeat(129)),
                List.of(row(1, "h1", "Test_RcResult_H1")));

        // when / then
        assertThatThrownBy(() -> results.receive(body(tooMany))).isInstanceOf(InvalidRacecastRequestException.class)
                .hasMessage("entries must hold at most 64 rows");
        assertThatThrownBy(() -> results.receive(longEntry)).isInstanceOf(InvalidRacecastRequestException.class)
                .hasMessage("driver and entry must hold at most 128 characters");
        assertThat(drafts.findByRaceId(leg.getId())).as("a rejected body stores nothing").isEmpty();
    }

    @Test
    void givenOpenDraft_whenDiscarding_thenStatusSaysDiscarded() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();

        // when
        results.discard(draft.getId());

        // then
        assertThat(results.status(ref, leg.getId().toString()).orElseThrow().message()).isEqualTo("Discarded in CTC Manager");
        assertThat(results.openDrafts()).noneMatch(open -> open.draftId().equals(draft.getId()));
    }

    private ResultBody body(ResultBody.Row... rows) {
        return new ResultBody(1, ref, leg.getId().toString(), null, null, null, List.of(rows));
    }

    private static ResultBody.Row row(int pos, String entry, String driver) {
        return new ResultBody.Row(pos, entry, driver, null, true, "finished");
    }

    private List<RaceResultForm> formRows(String... psnIds) {
        return java.util.Arrays.stream(psnIds).map(psnId -> {
            var form = new RaceResultForm();
            form.setDriverId(driverId(psnId));
            form.setDriverPsnId(psnId);
            form.setPosition(9);
            form.setQualiPosition(9);
            return form;
        }).toList();
    }

    private RaceService.RaceResultData saved(String psnId, int position, int quali) {
        return new RaceService.RaceResultData(driverId(psnId), psnId, null, position, quali, false);
    }

    private UUID driverId(String psnId) {
        return lineups.findByRaceId(leg.getId()).stream().filter(l -> l.getDriver().getPsnId().equals(psnId))
                .findFirst().orElseThrow().getDriver().getId();
    }
}
