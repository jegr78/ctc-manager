package org.ctc.discord.picks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;
import org.ctc.discord.picks.PublicAnswers.Answer;
import org.ctc.domain.stats.StatsLookupException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PublicAnswersTest {
    private static final Answer ANSWER = new Answer(new PickGatewayMessage.Embed("Test Alpha", null, "Alltime", List.of(), null),
            new PickGatewayMessage.Image("team-card.png", new byte[]{1}), "ctc-stats:share:x");
    private final Clock clock = Clock.fixed(PickGatewayReplyTest.NOW, ZoneOffset.UTC);
    private final PickGatewayResponse response = mock(PickGatewayResponse.class);
    private final PickGatewayResponse.Continuation continuation = mock(PickGatewayResponse.Continuation.class);
    private final PublicWorkBudget budget = new PublicWorkBudget(new PickGatewaySettings());
    private final PublicReplyLimit limit = new PublicReplyLimit(clock);
    private final PublicAnswers answers = new PublicAnswers(budget, limit);

    @BeforeEach
    void setUp() {
        // given
        when(response.deferPrivate()).thenReturn(CompletableFuture.completedFuture(continuation));
    }

    @Test
    void givenAnswerWithImage_whenAnswering_thenSendItPrivatelyWithTheShareButton() {
        // when
        answers.answer(event("200"), reply(), () -> ANSWER);
        // then
        var sent = ArgumentCaptor.forClass(PickGatewayMessage.class);
        verify(continuation).replyPrivate(sent.capture());
        assertThat(sent.getValue().embed()).isEqualTo(ANSWER.embed());
        assertThat(sent.getValue().image()).isEqualTo(ANSWER.image());
        assertThat(sent.getValue().buttons()).containsExactly(new PickGatewayMessage.Button("ctc-stats:share:x", "Share in channel"));
        verify(continuation, never()).postVisible(any());
        assertThat(limit.start("200")).as("a delivered answer starts the wait").isEqualTo("Try again in 10 seconds.");
        assertFree();
    }

    @Test
    void givenMemberWithinTheWait_whenAsking_thenRefuseWithoutWork() {
        // given
        answers.answer(event("200"), reply(), () -> ANSWER);
        Supplier<Answer> work = mock();
        // when
        answers.answer(event("200"), reply(), work);
        // then
        verify(response).replyPrivate("Try again in 10 seconds.");
        verifyNoInteractions(work);
    }

    @Test
    void givenFailedLookup_whenAnswering_thenShowItEscapedAndDelayTheNextRequest() {
        // when
        answers.answer(event("200"), reply(), () -> { throw new StatsLookupException("No results for Test_Max_Power in 2026 | #1"); });
        // then
        verify(continuation).replyPrivate("No results for Test\\_Max\\_Power in 2026 \\| \\#1");
        assertThat(limit.start("200")).isEqualTo("Try again in 2 seconds.");
        assertFree();
    }

    @Test
    void givenThrowingWork_whenAnswering_thenSayItFailedAndReleaseSlotAndMember() {
        // when
        answers.answer(event("200"), reply(), () -> { throw new IllegalStateException("Test failure"); });
        // then
        verify(continuation).replyPrivate(PublicAnswers.FAILED);
        assertThat(limit.start("200")).isEqualTo("Try again in 2 seconds.");
        assertFree();
    }

    @Test
    void givenNoFreeWorker_whenAnswering_thenSayBusyAndAdmitTheNextRequest() {
        // given
        assertThat(budget.slots().tryAcquire()).isTrue();
        // when
        answers.answer(event("200"), reply(), () -> ANSWER);
        // then
        verify(response).replyPrivate(PublicAnswers.BUSY);
        assertThat(limit.start("200")).isNull();
        assertThat(budget.slots().availablePermits()).as("a refused request returns no permit it never took").isZero();
    }

    @Test
    void givenSaturatedPool_whenAnswering_thenReleaseSlotAndMember() {
        // when
        answers.answer(event("200"), reply(task -> { throw new RejectedExecutionException(); }), () -> ANSWER);
        // then
        assertThat(limit.start("200")).isNull();
        assertFree();
    }

    @Test
    void givenLateInteractionOrFailedAcknowledgement_whenAnswering_thenReleaseSlotAndMemberOnce() {
        // given
        var late = new PickGatewayReply(response, clock, PickGatewayReplyTest.NOW.minusSeconds(5), () -> 0, Runnable::run);
        // when
        answers.answer(event("200"), late, () -> ANSWER);
        when(response.deferPrivate()).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("Test failure")));
        answers.answer(event("200"), reply(), () -> ANSWER);
        // then
        assertThat(limit.start("200")).isNull();
        assertFree();
    }

    @Test
    void givenRunningRequest_whenTheSameMemberAsksAgain_thenRefuseOnlyTheSecond() {
        // given
        var pending = new CompletableFuture<PickGatewayResponse.Continuation>();
        when(response.deferPrivate()).thenReturn(pending);
        answers.answer(event("200"), reply(), () -> ANSWER);
        // when
        answers.answer(event("200"), reply(), () -> ANSWER);
        pending.complete(continuation);
        // then
        verify(response).replyPrivate(PublicReplyLimit.RUNNING);
        verify(continuation).replyPrivate(any(PickGatewayMessage.class));
        assertFree();
    }

    @Test
    void givenShare_whenPosting_thenConfirmPrivatelyAndShowThePictureOnceAMinute() {
        // when
        answers.share(event("200"), reply(), () -> ANSWER);
        answers.share(event("200"), reply(), () -> ANSWER);
        // then
        var sent = ArgumentCaptor.forClass(PickGatewayMessage.class);
        var order = inOrder(continuation);
        order.verify(continuation).replyPrivate("Sharing in this channel.");
        order.verify(continuation).postVisible(sent.capture());
        assertThat(sent.getValue().content()).isEqualTo("Shared by Test\\_Member");
        assertThat(sent.getValue().image()).isEqualTo(ANSWER.image());
        assertThat(sent.getValue().buttons()).isEmpty();
        verify(response).replyPrivate(PublicReplyLimit.SHARED);
        assertThat(limit.start("200")).as("a share never delays the next answer").isNull();
        assertFree();
    }

    @Test
    void givenShareOfSomethingGone_whenClicking_thenSayItOnlyPrivatelyAndDelayTheNextShare() {
        // when
        answers.share(event("200"), reply(), () -> { throw new StatsLookupException("No season found"); });
        // then
        verify(continuation).replyPrivate(PublicAnswers.GONE);
        verify(continuation, never()).postVisible(any());
        assertThat(limit.startShare("200")).isEqualTo("Try again in 2 seconds.");
        assertFree();
    }

    private void assertFree() { assertThat(budget.slots().availablePermits()).as("free permits").isEqualTo(1); }

    private PickGatewayReply reply() { return reply(Runnable::run); }

    private PickGatewayReply reply(Executor pool) { return new PickGatewayReply(response, clock, PickGatewayReplyTest.NOW, () -> 0, pool); }

    private PickGatewayInteraction event(String user) {
        return new PickGatewayInteraction("1", "100", "300", user, PickGatewayInteraction.Kind.COMMAND, "stats", Map.of(), PickGatewayReplyTest.NOW,
                response, null, null, "Test_Member");
    }
}
