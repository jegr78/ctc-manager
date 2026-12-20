package org.ctc.sitegen.calendar;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import net.fortuna.ical4j.data.ParserException;
import org.ctc.integration.ExternalIntegrationDisabledException;
import org.ctc.integration.OutboundPolicy;
import org.ctc.sitegen.SiteProperties;
import org.ctc.util.LogSanitizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.ClientHttpResponse;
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
    private static final Executor DOWNLOADS = Executors.newVirtualThreadPerTaskExecutor();
    private static final String TIMED_OUT = "feed download timed out";
    private static final String UNREADABLE = "feed could not be read";

    private final SiteProperties.Calendar calendar;
    private final OutboundPolicy outboundPolicy;
    private final CalendarFeedParser parser;
    private final RestClient client;
    private final Duration timeout;

    @Autowired
    public CalendarFeedService(SiteProperties properties, OutboundPolicy outboundPolicy) {
        this(properties, outboundPolicy, TIMEOUT);
    }

    CalendarFeedService(SiteProperties properties, OutboundPolicy outboundPolicy, Duration timeout) {
        this.timeout = timeout;
        Duration backstop = timeout.multipliedBy(2);
        this.calendar = properties.getCalendar();
        this.outboundPolicy = outboundPolicy;
        this.parser = new CalendarFeedParser(calendar.getDefaultDuration());
        var requestFactory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(backstop).build());
        requestFactory.setReadTimeout(backstop);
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
            var parsed = parser.parse(new ByteArrayInputStream(body), CalendarWindow.around(now));
            return CalendarFeed.available(parsed.occurrences(), parsed.notice());
        } catch (IOException | ParserException | RuntimeException failure) {
            return unavailable("feed could not be read", failure);
        }
    }

    private byte[] download(URI uri) throws FeedFailure {
        long started = System.nanoTime();
        var response = new AtomicReference<ClientHttpResponse>();
        var future = CompletableFuture.supplyAsync(() -> fetch(uri, response), DOWNLOADS);
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            future.cancel(true);
            closeQuietly(response.get());
            throw new FeedFailure(TIMED_OUT, expired);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            closeQuietly(response.get());
            throw new FeedFailure(UNREADABLE, interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof FeedFailure feedFailure) throw feedFailure;
            boolean expired = timedOut(failed) || System.nanoTime() - started >= timeout.toNanos();
            throw new FeedFailure(expired ? TIMED_OUT : UNREADABLE, failed.getCause());
        }
    }

    private byte[] fetch(URI uri, AtomicReference<ClientHttpResponse> opened) {
        try {
            return client.get().uri(uri).exchange((request, response) -> {
                opened.set(response);
                int status = response.getStatusCode().value();
                if (!response.getStatusCode().is2xxSuccessful()) throw new FeedFailure("feed download failed (HTTP " + status + ")", null);
                byte[] data = response.getBody().readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) throw new FeedFailure("feed is larger than 1 MB", null);
                return data;
            }, true);
        } catch (RestClientException failure) {
            if (failure.getCause() instanceof FeedFailure feedFailure) throw new CompletionException(feedFailure);
            throw failure;
        }
    }

    private static boolean timedOut(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) return true;
        }
        return false;
    }

    private static void closeQuietly(ClientHttpResponse response) {
        if (response != null) response.close();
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
