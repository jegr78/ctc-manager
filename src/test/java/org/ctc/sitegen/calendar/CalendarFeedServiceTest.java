package org.ctc.sitegen.calendar;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.ctc.integration.OutboundPolicy;
import org.ctc.sitegen.SiteProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.mock.env.MockEnvironment;

class CalendarFeedServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T12:00:00Z");
    private static final String PATH = "/calendar/ical/communityteamcup%40gmail.com/public/basic.ics";

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(options().dynamicPort()).build();

    private static CalendarFeedService service(boolean outbound, Duration timeout) {
        var properties = new SiteProperties();
        properties.getCalendar().setIcsUrl(wm.baseUrl() + PATH);
        return new CalendarFeedService(properties, new OutboundPolicy(outbound, new MockEnvironment()), timeout);
    }

    private static byte[] fixture(String name) throws IOException {
        return Files.readAllBytes(Path.of("src/test/resources/sitegen/calendar", name));
    }

    @Test
    void givenValidFeed_whenLoad_thenOccurrencesAvailable() throws IOException {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200).withBody(fixture("utc.ics"))));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.isAvailable()).as("feed is available").isTrue();
        assertThat(feed.occurrences()).as("occurrences parsed").isNotEmpty();
    }

    @Test
    void givenNotFound_whenLoad_thenHttpStatusReason() {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(404)));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("feed download failed (HTTP 404)");
    }

    @Test
    void givenRedirect_whenLoad_thenItIsNotFollowed() throws IOException {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(302).withHeader("Location", wm.baseUrl() + "/elsewhere")));
        wm.stubFor(get(urlPathEqualTo("/elsewhere")).willReturn(aResponse().withStatus(200).withBody(fixture("utc.ics"))));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("feed download failed (HTTP 302)");
        wm.verify(0, getRequestedFor(urlPathEqualTo("/elsewhere")));
    }

    @Test
    void givenOversizedBody_whenLoad_thenTooLargeReason() {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200).withBody(new byte[1_048_577])));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("feed is larger than 1 MB");
    }

    @Test
    void givenSlowResponse_whenLoad_thenTimedOutReason() {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200).withFixedDelay(2000)));

        // when
        CalendarFeed feed = service(true, Duration.ofMillis(300)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("feed download timed out");
    }

    @Test
    void givenStalledBody_whenLoad_thenTimedOutReason() throws Exception {
        // given
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Thread stall = Thread.ofVirtual().start(() -> {
                try (Socket socket = server.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\nBEGIN".getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    Thread.sleep(8000);
                } catch (IOException | InterruptedException ignored) {
                    // the client gave up
                }
            });
            var properties = new SiteProperties();
            properties.getCalendar().setIcsUrl("http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort() + "/feed.ics");
            var service = new CalendarFeedService(properties, new OutboundPolicy(true, new MockEnvironment()), Duration.ofMillis(500));

            // when
            long start = System.nanoTime();
            CalendarFeed feed = service.load(NOW);

            // then
            assertThat(feed.failure()).isEqualTo("feed download timed out");
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("load returns near the deadline").isLessThan(Duration.ofSeconds(4));
            stall.interrupt();
        }
    }

    @Test
    void givenCappedFeed_whenLoad_thenNoticeIsPassedOn() throws IOException {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200).withBody(fixture("cap-single.ics"))));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.isAvailable()).as("feed is available").isTrue();
        assertThat(feed.notice()).isEqualTo("more than 2000 occurrences, keeping the earliest");
        assertThat(feed.shownUntil()).as("the end of the shown range is passed on")
                .isEqualTo(feed.occurrences().getLast().sortKey());
    }

    @Test
    void givenSyntacticallyInvalidHttpUrl_whenLoad_thenCouldNotBeReadReason() {
        // given
        var properties = new SiteProperties();
        properties.getCalendar().setIcsUrl("http://calendar example.org/feed.ics");
        var service = new CalendarFeedService(properties, new OutboundPolicy(true, new MockEnvironment()), Duration.ofSeconds(5));

        // when
        CalendarFeed feed = service.load(NOW);

        // then
        assertThat(feed.failure()).as("invalid URL is a failure, not an exception").isEqualTo("feed could not be read");
    }

    @Test
    void givenHtmlBody_whenLoad_thenCouldNotBeReadReason() {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200).withBody("<html><body>Sign in</body></html>")));

        // when
        CalendarFeed feed = service(true, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("feed could not be read");
    }

    @Test
    void givenOutboundDisabled_whenLoad_thenNoRequestAndDisabledReason() {
        // given
        wm.stubFor(get(urlPathEqualTo(PATH)).willReturn(aResponse().withStatus(200)));
        int before = wm.countRequestsMatching(getRequestedFor(urlPathEqualTo(PATH)).build()).getCount();

        // when
        CalendarFeed feed = service(false, Duration.ofSeconds(5)).load(NOW);

        // then
        assertThat(feed.failure()).isEqualTo("outbound access is disabled");
        assertThat(wm.countRequestsMatching(getRequestedFor(urlPathEqualTo(PATH)).build()).getCount())
                .as("no request reached the feed host").isEqualTo(before);
    }
}
