package org.ctc.publicweb;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

class ClientRequestLimiterTest {

    private static final Instant START = Instant.parse("2026-12-20T20:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final ClientRequestLimiter limiter = new ClientRequestLimiter(clock, List.of("127.0.0.1/32", "::1/128"), 120, Duration.ofMinutes(1));

    @Test
    void givenUntrustedRemoteWithForwardedHeader_whenCounting_thenRemoteAddressIsTheClient() {
        // given
        var request = request("203.0.113.7", "198.51.100.1, 198.51.100.2");

        // when
        var client = limiter.client(request);

        // then
        assertThat(client).as("a header from an untrusted peer is ignored").isEqualTo("203.0.113.7");
    }

    @Test
    void givenTrustedProxyWithForwardedHeader_whenCounting_thenRightmostEntryIsTheClient() {
        // given
        var request = request("127.0.0.1", "10.0.0.9, 198.51.100.2 ");

        // when
        var client = limiter.client(request);

        // then
        assertThat(client).as("the proxy appends the real peer last").isEqualTo("198.51.100.2");
    }

    @Test
    void givenTrustedIpv6ProxyWithoutHeader_whenCounting_thenRemoteAddressIsTheClient() {
        // given
        var request = request("0:0:0:0:0:0:0:1", null);

        // when
        var client = limiter.client(request);

        // then
        assertThat(client).as("an IPv6 peer counts by its /64").isEqualTo("0000000000000000::/64");
    }

    @Test
    void given121RequestsInOneMinute_whenFiltering_thenLastAnswers429() throws Exception {
        // given
        for (int i = 0; i < 120; i++) {
            assertThat(filter(request("203.0.113.7", null)).getStatus()).as("request %d is within the limit", i + 1)
                    .isEqualTo(200);
        }

        // when
        var response = filter(request("203.0.113.7", null));

        // then
        assertThat(response.getStatus()).as("the 121st request in one minute is refused").isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isNotBlank();
        assertThat(filter(request("203.0.113.8", null)).getStatus()).as("another client keeps its own budget")
                .isEqualTo(200);
    }

    @Test
    void givenLimitReached_whenPartOfTheMinuteHasPassed_thenRetryAfterNamesTheRest() throws Exception {
        // given
        for (int i = 0; i < 120; i++) filter(request("203.0.113.7", null));

        // when
        clock.advance(Duration.ofMillis(42_500));

        // then
        assertThat(filter(request("203.0.113.7", null)).getHeader("Retry-After")).isEqualTo("18");
    }

    @Test
    void givenLimitReached_whenNextMinuteStarts_thenRequestsPassAgain() throws Exception {
        // given
        for (int i = 0; i < 121; i++) filter(request("203.0.113.7", null));

        // when
        clock.advance(Duration.ofSeconds(61));

        // then
        assertThat(filter(request("203.0.113.7", null)).getStatus()).isEqualTo(200);
    }

    @Test
    void givenLimitPerHour_whenFiltering_thenTheWindowLastsAnHour() throws Exception {
        // given
        var hourly = new ClientRequestLimiter(clock, List.of(), 5, Duration.ofHours(1));
        for (int i = 0; i < 5; i++) assertThat(filter(hourly, request("203.0.113.7", null)).getStatus()).isEqualTo(200);

        // when
        clock.advance(Duration.ofMinutes(59));
        var refused = filter(hourly, request("203.0.113.7", null));
        clock.advance(Duration.ofMinutes(1));

        // then
        assertThat(refused.getStatus()).as("the sixth request in one hour is refused").isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isEqualTo("60");
        assertThat(filter(hourly, request("203.0.113.7", null)).getStatus()).as("the next hour starts anew").isEqualTo(200);
    }

    @Test
    void givenManyIdleClients_whenAMinuteHasPassed_thenTheirCountersAreDropped() throws Exception {
        // given
        for (int i = 0; i < 50; i++) filter(request("203.0.113." + i, null));

        // when
        clock.advance(Duration.ofMinutes(2));
        filter(request("198.51.100.1", null));

        // then
        assertThat(limiter.trackedClients()).as("idle clients are forgotten").isEqualTo(1);
    }

    @Test
    void givenFullClientTable_whenNewClientArrives_thenOldestIsEvictedAndNewClientAllowed() throws Exception {
        // given
        var small = new ClientRequestLimiter(List.of("127.0.0.1/32"),
                new ClientWindows(clock, 120, Duration.ofMinutes(1), 3));
        for (int i = 0; i < 3; i++) {
            filter(small, request("203.0.113." + i, null));
            clock.advance(Duration.ofSeconds(1));
        }

        // when
        var response = filter(small, request("198.51.100.1", null));

        // then
        assertThat(response.getStatus()).as("a full table never refuses a client").isEqualTo(200);
        assertThat(small.trackedClients()).as("memory stays bounded").isEqualTo(3);
        assertThat(filter(small, request("203.0.113.2", null)).getStatus()).isEqualTo(200);
    }

    @Test
    void givenTwoAddressesInSameIpv6Slash64_whenCounting_thenTheyShareOneBudget() throws Exception {
        // given
        for (int i = 0; i < 60; i++) filter(request("2001:db8:1:2::" + Integer.toHexString(i + 1), null));
        for (int i = 0; i < 60; i++) filter(request("2001:db8:1:2:ffff::" + Integer.toHexString(i + 1), null));

        // when
        var response = filter(request("2001:db8:1:2:abcd::1", null));

        // then
        assertThat(response.getStatus()).as("rotating addresses inside one /64 does not reset the budget")
                .isEqualTo(429);
        assertThat(filter(request("2001:db8:1:3::1", null)).getStatus()).as("the next /64 has its own budget")
                .isEqualTo(200);
    }

    @Test
    void givenRequestRewrittenByForwardedHeaderFilter_whenCounting_thenSocketPeerDecides() throws Exception {
        // given
        var raw = request("203.0.113.7", "198.51.100.99");
        var rewritten = new AtomicReference<String>();
        var client = new AtomicReference<String>();

        // when
        new ForwardedHeaderFilter().doFilter(raw, new MockHttpServletResponse(), (wrapped, response) -> {
            rewritten.set(wrapped.getRemoteAddr());
            client.set(limiter.client((HttpServletRequest) wrapped));
        });

        // then
        assertThat(rewritten.get()).as("the framework filter trusts the header").isEqualTo("198.51.100.99");
        assertThat(client.get()).as("a spoofed X-Forwarded-For from an untrusted peer never picks the bucket")
                .isEqualTo("203.0.113.7");
    }

    @Test
    void givenTwoForwardedHeaderLines_whenCounting_thenLastEntryOfLastLineIsTheClient() {
        // given
        var request = request("127.0.0.1", "203.0.113.66");
        request.addHeader("X-Forwarded-For", "198.51.100.1, 198.51.100.2");

        // when
        var client = limiter.client(request);

        // then
        assertThat(client).as("a header line the client added in front cannot pick the bucket").isEqualTo("198.51.100.2");
    }

    @Test
    void givenUntrustedPeerSendingForwardedHeader_whenCountingRepeatedly_thenPeerIsLoggedOnce() {
        // given
        var logger = (Logger) LoggerFactory.getLogger(ClientRequestLimiter.class);
        var appender = new ListAppender<ILoggingEvent>();
        var level = logger.getLevel();
        logger.setLevel(Level.INFO);
        appender.start();
        logger.addAppender(appender);
        try {
            // when
            for (int i = 0; i < 3; i++) limiter.client(request("172.18.0.1", "198.51.100.2"));
            limiter.client(request("172.18.0.2", null));

            // then
            assertThat(appender.list).extracting(ILoggingEvent::getFormattedMessage)
                    .as("each untrusted peer that forwards is named once, peers without the header never")
                    .containsExactly("Ignoring X-Forwarded-For from untrusted peer 172.18.0.1");
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(level);
        }
    }

    private MockHttpServletResponse filter(MockHttpServletRequest request) throws Exception {
        return filter(limiter, request);
    }

    private static MockHttpServletResponse filter(ClientRequestLimiter target, MockHttpServletRequest request)
            throws Exception {
        var response = new MockHttpServletResponse();
        target.doFilter(request, response, new MockFilterChain());
        return response;
    }

    private static MockHttpServletRequest request(String remote, String forwardedFor) {
        var request = new MockHttpServletRequest("GET", "/live/x");
        request.setRemoteAddr(remote);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        return request;
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
