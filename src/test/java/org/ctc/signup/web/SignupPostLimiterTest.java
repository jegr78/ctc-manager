package org.ctc.signup.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SignupPostLimiterTest {

    private static final Instant START = Instant.parse("2026-12-28T20:00:00Z");
    private static final FilterChain ACCEPT = (request, response) -> SignupPostLimiter.accept((HttpServletRequest) request);
    private static final FilterChain REFUSE = (request, response) -> ((MockHttpServletResponse) response).setStatus(400);

    private final Clock clock = mock(Clock.class);
    private final SignupPostLimiter limiter = new SignupPostLimiter(clock, List.of(), 5);

    @BeforeEach
    void startClock() {
        when(clock.instant()).thenReturn(START);
    }

    @Test
    void givenFiveAcceptedSignups_whenAnotherComes_thenItWaitsForTheRestOfTheHour() throws Exception {
        // given
        for (int i = 0; i < 5; i++) assertThat(post(ACCEPT).getStatus()).isEqualTo(200);
        after(Duration.ofMinutes(17).plusSeconds(30));

        // when
        var refused = post(ACCEPT);

        // then
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isEqualTo("2550");
        assertThat(refused.getContentAsString())
                .isEqualTo("{\"message\":\"Too many signups were sent from your connection. Please try again in 43 minutes.\"}");

        // when / then
        after(Duration.ofMinutes(59).plusSeconds(1));
        assertThat(post(ACCEPT).getContentAsString()).contains("in 1 minute.");
        after(Duration.ofHours(1));
        assertThat(post(ACCEPT).getStatus()).isEqualTo(200);
    }

    @Test
    void givenRefusedAttempts_whenSigningUp_thenAllFivePlacesAreLeftUntilThirtyAttempts() throws Exception {
        // given
        for (int i = 0; i < 25; i++) assertThat(post(REFUSE).getStatus()).isEqualTo(400);

        // when / then
        for (int i = 0; i < 5; i++) assertThat(post(ACCEPT).getStatus()).isEqualTo(200);
        var refused = post(ACCEPT);
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getContentAsString()).contains("Too many attempts from your connection. Please try again in 60 minutes.");
    }

    @Test
    void givenFailedAnswer_whenTheSignupWasStoredOrNot_thenOnlyTheStoredOneKeepsItsPlace() {
        // given
        FilterChain lostAnswer = (request, response) -> {
            SignupPostLimiter.accept((HttpServletRequest) request);
            throw new IOException("the client is gone");
        };
        FilterChain broken = (request, response) -> {
            throw new ServletException("broken");
        };

        // when
        for (int i = 0; i < 8; i++) assertThatThrownBy(() -> post(broken)).isInstanceOf(ServletException.class);
        for (int i = 0; i < 5; i++) assertThatThrownBy(() -> post(lostAnswer)).isInstanceOf(IOException.class);

        // then
        assertThat(refusedFor(ACCEPT)).isTrue();
    }

    @Test
    void givenFourAcceptedSignups_whenTwoComeAtTheSameTime_thenOnlyOnePassesAndARefusedOneFreesThePlace() throws Exception {
        // given
        for (int i = 0; i < 4; i++) post(ACCEPT);
        var inside = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        FilterChain slowlyRefused = (request, response) -> {
            inside.countDown();
            try {
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
        try (var worker = Executors.newSingleThreadExecutor()) {
            var fifth = worker.submit(() -> post(slowlyRefused));
            assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();

            // when / then
            var meanwhile = post(ACCEPT);
            assertThat(meanwhile.getStatus()).as("the place is taken while the fifth is under way").isEqualTo(429);
            assertThat(meanwhile.getHeader("Retry-After")).as("it can be free soon").isEqualTo("30");
            assertThat(meanwhile.getContentAsString()).contains("Please try again in 1 minute.");
            release.countDown();
            fifth.get(10, TimeUnit.SECONDS);
            assertThat(refusedFor(ACCEPT)).as("the refused one gave its place back").isFalse();
            assertThat(post(ACCEPT).getHeader("Retry-After")).as("five are stored and none is under way").isEqualTo("3600");
        } finally {
            release.countDown();
        }
    }

    @Test
    void givenPlaceFromAnEarlierHour_whenItIsGivenBack_thenTheNewHourKeepsItsCount() throws Exception {
        // given
        FilterChain refusedInTheNextHour = (request, response) -> {
            after(Duration.ofHours(1));
            try {
                for (int i = 0; i < 5; i++) post(ACCEPT);
            } catch (Exception unexpected) {
                throw new ServletException(unexpected);
            }
        };

        // when
        post(refusedInTheNextHour);

        // then
        assertThat(refusedFor(ACCEPT)).isTrue();
    }

    private void after(Duration duration) {
        when(clock.instant()).thenReturn(START.plus(duration));
    }

    private boolean refusedFor(FilterChain chain) {
        try {
            return post(chain).getStatus() == 429;
        } catch (ServletException | IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private MockHttpServletResponse post(FilterChain chain) throws ServletException, IOException {
        var request = new MockHttpServletRequest("POST", "/signup");
        request.setRemoteAddr("203.0.113.7");
        var response = new MockHttpServletResponse();
        limiter.doFilter(request, response, chain);
        return response;
    }
}
