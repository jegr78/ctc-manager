package org.ctc.discord;

import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ThreadLocalRandom;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.exception.DiscordApiExceptionMapper;
import org.ctc.discord.exception.DiscordTransientException;
import org.ctc.discord.util.BucketState;
import org.ctc.integration.OutboundPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class DiscordRateLimitInterceptor implements ClientHttpRequestInterceptor {
    public static final String SEND_DEADLINE="ctc.discord.send-deadline";
    public static final String UNCERTAIN_CREATION="ctc.discord.uncertain-creation";
    /** Marks a POST that Discord deduplicates, such as a message with an enforced nonce, so a 5xx may be retried. */
    public static final String IDEMPOTENT_POST="ctc.discord.idempotent-post";
    /** Marks a read whose caller holds locks: a 429 or 5xx fails at once instead of sleeping. */
    public static final String FAIL_FAST="ctc.discord.fail-fast";

	private static final int MAX_429_RETRIES = 3;
	private static final long[] DEFAULT_FIVE_XX_BACKOFF_MS = {200L, 1000L, 5000L};

	private final Clock clock;
	private final OutboundPolicy outboundPolicy;
	private final long jitterMinMs;
	private final long jitterMaxMs;
	private final long[] fiveXxBackoffMs;
	private final long maxRetryAfterMs;
	private final ConcurrentMap<String, BucketState> buckets = new ConcurrentHashMap<>();

	public DiscordRateLimitInterceptor(
			Clock clock,
			@Value("${app.discord.rate-limit.jitter-ms:100-500}") String jitterRange,
			@Value("${app.discord.rate-limit.fivexx-backoff-ms:}") String fiveXxBackoffCsv,
			@Value("${app.discord.rate-limit.max-retry-after-ms:10000}") long maxRetryAfterMs,
			OutboundPolicy outboundPolicy) {
		this.clock = clock;
		this.outboundPolicy = outboundPolicy;
		this.maxRetryAfterMs = maxRetryAfterMs;
		long[] jitter = parseJitter(jitterRange);
		this.jitterMinMs = jitter[0];
		this.jitterMaxMs = jitter[1];
		this.fiveXxBackoffMs = parseBackoff(fiveXxBackoffCsv);
	}

	@Override
	public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
			throws IOException {
		outboundPolicy.requireEnabled();
		int four29Attempts = 0;
		int fiveXxAttempts = 0;
		while (true) {
            Object authority=request.getAttributes().get(SEND_DEADLINE);
            if(authority!=null && (!(authority instanceof Instant deadline) || !clock.instant().isBefore(deadline))) {
                throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
                        new IOException("Incident send authority expired before its HTTP attempt"),fiveXxAttempts==0);
            }
			ClientHttpResponse response = execution.execute(request, body);
			int status = response.getStatusCode().value();
			updateBucket(response.getHeaders());
            if ((status == 429 || status >= 500 && status < 600) && Boolean.TRUE.equals(request.getAttributes().get(FAIL_FAST))) {
                response.close();
                throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
                        new IOException("A locked access read is not retried"), true);
            }
			if (status == 429) {
				if (four29Attempts >= MAX_429_RETRIES) {
					response.close();
					throw new DiscordTransientException(
							DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
							new IOException("Rate-limit exhausted after " + MAX_429_RETRIES + " retries"), fiveXxAttempts == 0);
				}
				long retryAfterMs = retryDelayMs(response.getHeaders());
				response.close();
				if (retryAfterMs > maxRetryAfterMs) {
					throw new DiscordTransientException(
							DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
							new IOException("Retry-After of " + retryAfterMs + " ms exceeds " + maxRetryAfterMs + " ms"), fiveXxAttempts == 0);
				}
				long sleepMs = retryAfterMs + jitterMs();
				sleep(sleepMs);
				four29Attempts++;
				continue;
			}
			if (status >= 500 && status < 600) {
                // A POST creates something; retrying an unknown outcome would post or create it twice.
                if (Boolean.TRUE.equals(request.getAttributes().get(UNCERTAIN_CREATION))
                        || org.springframework.http.HttpMethod.POST.equals(request.getMethod())
                        && !Boolean.TRUE.equals(request.getAttributes().get(IDEMPOTENT_POST))) {
                    response.close();
                    throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
                            new IOException("Creation outcome is uncertain; reconcile its incident marker"));
                }
				if (fiveXxAttempts >= fiveXxBackoffMs.length) {
					response.close();
					throw new DiscordTransientException(
							DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
							new IOException("5xx exhausted after " + fiveXxBackoffMs.length + " retries"));
				}
				long sleepMs = fiveXxBackoffMs[fiveXxAttempts];
				response.close();
				sleep(sleepMs);
				fiveXxAttempts++;
				continue;
			}
            boolean write = java.util.Set.of(org.springframework.http.HttpMethod.POST, org.springframework.http.HttpMethod.PATCH,
                    org.springframework.http.HttpMethod.PUT, org.springframework.http.HttpMethod.DELETE).contains(request.getMethod());
            if (status >= 300 && status < 400 || write && fiveXxAttempts > 0 && status >= 400) {
                response.close();
                throw new DiscordTransientException(DiscordApiExceptionMapper.TRANSIENT_MESSAGE,
                        new IOException("The request did not establish a confirmed remote outcome"));
            }
			return response;
		}
	}

	public BucketState bucketState(String bucketName) {
		return buckets.get(bucketName);
	}

	private void updateBucket(HttpHeaders headers) {
		String bucket = headers.getFirst("X-RateLimit-Bucket");
		if (!hasText(bucket)) {
			return;
		}
		int remaining = parseIntSafe(headers.getFirst("X-RateLimit-Remaining"), 0);
		double resetAfter = parseDoubleSafe(headers.getFirst("X-RateLimit-Reset-After"), 0.0);
		long resetAtMillis = clock.instant().toEpochMilli() + Math.round(resetAfter * 1000.0);
		buckets.put(bucket, new BucketState(remaining, Instant.ofEpochMilli(resetAtMillis)));
	}

	private static int parseIntSafe(String value, int defaultValue) {
		if (!hasText(value)) {
			return defaultValue;
		}
		try {
			return Integer.parseInt(value.trim());
		} catch (NumberFormatException _) {
			return defaultValue;
		}
	}

	private static double parseDoubleSafe(String value, double defaultValue) {
		if (!hasText(value)) {
			return defaultValue;
		}
		try {
			return Double.parseDouble(value.trim());
		} catch (NumberFormatException _) {
			return defaultValue;
		}
	}

	/** Retry-After, else the bucket's reset, else one second: an immediate retry would hit the same limit. */
	private static long retryDelayMs(HttpHeaders headers) {
		Long retryAfter = secondsAsMs(headers.getFirst("Retry-After"));
		if (retryAfter != null) return retryAfter;
		Long reset = secondsAsMs(headers.getFirst("X-RateLimit-Reset-After"));
		return reset != null ? reset : 1000L;
	}

	private static Long secondsAsMs(String value) {
		if (!hasText(value)) return null;
		try {
			double seconds = Double.parseDouble(value.trim());
			return Double.isFinite(seconds) ? Math.max(0L, Math.round(seconds * 1000.0)) : null;
		} catch (NumberFormatException _) {
			return null;
		}
	}

	private long jitterMs() {
		if (jitterMaxMs <= jitterMinMs) {
			return jitterMinMs;
		}
		return jitterMinMs + (long) (ThreadLocalRandom.current().nextDouble() * (jitterMaxMs - jitterMinMs));
	}

	private void sleep(long ms) throws IOException {
		if (ms <= 0L) {
			return;
		}
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while sleeping for rate-limit backoff", e);
		}
	}

	private static long[] parseJitter(String range) {
		if (!hasText(range)) {
			return new long[] {100L, 500L};
		}
		String trimmed = range.trim();
		if (trimmed.contains("-")) {
			String[] parts = trimmed.split("-", 2);
			long lo = Long.parseLong(parts[0].trim());
			long hi = Long.parseLong(parts[1].trim());
			return new long[] {lo, hi};
		}
		long single = Long.parseLong(trimmed);
		return new long[] {single, single};
	}

	private static long[] parseBackoff(String csv) {
		if (!hasText(csv)) {
			return DEFAULT_FIVE_XX_BACKOFF_MS;
		}
		String[] parts = csv.split(",");
		long[] out = new long[parts.length];
		for (int i = 0; i < parts.length; i++) {
			out[i] = Long.parseLong(parts[i].trim());
		}
		return out;
	}
}
