package org.ctc.racecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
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
    @Autowired RacecastQualifyingMemory memory;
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
    void givenStoredQualifyingOrder_whenResendingAfterTheMemoryLostIt_thenKeepTheStoredOrder() {
        // given
        live.live(new LiveState(1, ref, leg.getId().toString(), "qualifying", List.of(
                new LiveState.Row(1, "a1", "Test_RcResult_A1", null, null), new LiveState.Row(2, "h1", "Test_RcResult_H1", null, null)), null));
        results.receive(body(row(1, "h1", "Test_RcResult_H1"), row(2, "a1", "Test_RcResult_A1")));
        memory.remember(ref, leg.getId(), java.util.Map.of());

        // when
        results.receive(body(row(1, "a1", "Test_RcResult_A1"), row(2, "h1", "Test_RcResult_H1")));

        // then
        var grid = results.review(leg.getId()).orElseThrow().grid();
        assertThat(grid).as("a resend without a known order keeps the one the draft already holds")
                .containsEntry(driverId("Test_RcResult_A1"), 1).containsEntry(driverId("Test_RcResult_H1"), 2);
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
    void givenReviewedDraft_whenConfirming_thenSaveTheLegAndMarkTheDraftConfirmed() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1"), row(2, "a1", "Test_RcResult_A1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        var data = List.of(saved("Test_RcResult_H1", 1, 1), saved("Test_RcResult_A1", 2, 2));

        // when
        results.confirm(leg.getId(), draft.getId(), draft.getRevision(), data, "test-manager");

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
        assertThatThrownBy(() -> results.confirm(leg.getId(), draft.getId(), reviewed, data, "test-manager"))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed");
        assertThat(races.findById(leg.getId()).orElseThrow().getResults()).as("a stale review saves nothing").isEmpty();
    }

    @Test
    void givenDiscardedDraft_whenConfirmingIt_thenRejectWithoutSaving() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        int revision = draft.getRevision();
        results.discard(draft.getId());
        var data = List.of(saved("Test_RcResult_H1", 1, 1));

        // when / then
        assertThatThrownBy(() -> results.confirm(leg.getId(), draft.getId(), revision, data, "test-manager"))
                .as("a discarded draft is no longer open").isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed");
        assertThat(races.findById(leg.getId()).orElseThrow().getResults()).isEmpty();
    }

    @Test
    void givenConfirmedDraft_whenConfirmingItAgain_thenRejectTheSecondSave() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        var data = List.of(saved("Test_RcResult_H1", 1, 1));
        results.confirm(leg.getId(), draft.getId(), draft.getRevision(), data, "test-manager");

        // when / then
        assertThatThrownBy(() -> results.confirm(leg.getId(), draft.getId(), draft.getRevision(), data, "test-manager"))
                .as("a confirmed draft confirms once").isInstanceOf(BusinessRuleException.class).hasMessageContaining("changed");
    }

    @Test
    void givenDraftOfAnotherRace_whenConfirmingItForThisRace_thenRejectWithoutSaving() {
        // given
        results.receive(body(row(1, "h1", "Test_RcResult_H1")));
        var draft = drafts.findByRaceId(leg.getId()).orElseThrow();
        var otherRace = helper.createFullSeasonFixture("Test_RcResultOther").race();
        var data = List.<RaceService.RaceResultData>of();

        // when / then
        assertThatThrownBy(() -> results.confirm(otherRace.getId(), draft.getId(), draft.getRevision(), data, "test-manager"))
                .as("a draft saves only into its own race").isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("no longer exists");
        assertThat(drafts.findById(draft.getId()).orElseThrow().getStatus()).isEqualTo(RacecastDraftStatus.OPEN);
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

    private RaceService.RaceResultData saved(String psnId, int position, int quali) {
        return new RaceService.RaceResultData(driverId(psnId), psnId, null, position, quali, false);
    }

    private UUID driverId(String psnId) {
        return lineups.findByRaceId(leg.getId()).stream().filter(l -> l.getDriver().getPsnId().equals(psnId))
                .findFirst().orElseThrow().getDriver().getId();
    }
}
