package org.ctc.sitegen.calendar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;
import net.fortuna.ical4j.data.ParserException;
import org.ctc.integration.ExternalIntegrationDisabledException;
import org.ctc.integration.OutboundPolicy;
import org.ctc.sitegen.SiteProperties;
import org.ctc.util.LogSanitizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Downloads the public calendar feed and expands it for the page window; failures become a short public reason, never an exception. */
@Slf4j
@Service
public class CalendarFeedService {

    static final int MAX_BYTES = 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final SiteProperties.Calendar calendar;
    private final OutboundPolicy outboundPolicy;
    private final CalendarFeedParser parser;
    private final RestClient client;

    @Autowired
    public CalendarFeedService(SiteProperties properties, OutboundPolicy outboundPolicy) {
        this(properties, outboundPolicy, TIMEOUT);
    }

    CalendarFeedService(SiteProperties properties, OutboundPolicy outboundPolicy, Duration timeout) {
        this.calendar = properties.getCalendar();
        this.outboundPolicy = outboundPolicy;
        this.parser = new CalendarFeedParser(calendar.getDefaultDuration());
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(timeout).build());
        requestFactory.setReadTimeout(timeout);
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    public CalendarFeed load(Instant now) {
        byte[] body;
        try {
            outboundPolicy.requireEnabled();
            body = download(URI.create(calendar.getIcsUrl()));
        } catch (FeedFailure failure) {
            return unavailable(failure.getMessage(), failure.getCause());
        } catch (ExternalIntegrationDisabledException failure) {
            return unavailable("outbound access is disabled", null);
        } catch (IOException | RuntimeException failure) {
            return unavailable("feed could not be read", failure);
        }
        try {
            return CalendarFeed.available(parser.parse(new ByteArrayInputStream(body), CalendarWindow.around(now)));
        } catch (IOException | ParserException | RuntimeException failure) {
            return unavailable("feed could not be read", failure);
        }
    }

    // CodeQL FP: java/ssrf — the URL is the configured ctc.site.calendar.ics-url, never request input
    private byte[] download(URI uri) throws FeedFailure {
        try {
            return client.get().uri(uri).exchange((request, response) -> {
                int status = response.getStatusCode().value();
                if (!response.getStatusCode().is2xxSuccessful()) throw new FeedFailure("feed download failed (HTTP " + status + ")", null);
                byte[] data = response.getBody().readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) throw new FeedFailure("feed is larger than 1 MB", null);
                return data;
            }, true);
        } catch (RestClientException failure) {
            if (failure.getCause() instanceof FeedFailure feedFailure) throw feedFailure;
            boolean timedOut = failure.getCause() instanceof HttpTimeoutException || failure.getCause() instanceof SocketTimeoutException;
            throw new FeedFailure(timedOut ? "feed download timed out" : "feed could not be read", failure);
        }
    }

    private CalendarFeed unavailable(String reason, Throwable cause) {
        log.warn("Calendar feed unavailable: {} ({})", reason, cause == null ? "-" : LogSanitizer.sanitize(String.valueOf(cause)));
        return CalendarFeed.unavailable(reason);
    }

    private static final class FeedFailure extends IOException {
        FeedFailure(String reason, Throwable cause) {
            super(reason, cause);
        }
    }
}
