package org.ctc.discord.picks;

import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.event.DiscordGlobalConfigSavedEvent;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.transaction.event.TransactionalEventListener;

/** The single outgoing Gateway connection; it starts when picks or stats are switched on and repeats a failed start. */
@Slf4j
public class DiscordPicksGateway implements SmartLifecycle, DisposableBean {
    private static final int MAX_RETRY_MINUTES = 5;
    private final java.util.function.BooleanSupplier anyEnabled;
    private final DiscordGlobalConfigRepository configs;
    private final PickGatewayTransport transport;
    private final String botToken;
    private final PickGatewayDispatcher dispatcher;
    private final ScheduledExecutorService retries;

    public DiscordPicksGateway(PickGatewaySettings settings, DiscordGlobalConfigRepository configs, PickGatewayTransport transport,
                               String botToken, PickGatewayDispatcher dispatcher) {
        this(settings::isEnabled, configs, transport, botToken, dispatcher);
    }

    public DiscordPicksGateway(java.util.function.BooleanSupplier anyEnabled, DiscordGlobalConfigRepository configs,
                               PickGatewayTransport transport, String botToken, PickGatewayDispatcher dispatcher) {
        this(anyEnabled, configs, transport, botToken, dispatcher, Executors.newSingleThreadScheduledExecutor(retryThreads()));
    }

    DiscordPicksGateway(java.util.function.BooleanSupplier anyEnabled, DiscordGlobalConfigRepository configs, PickGatewayTransport transport,
                        String botToken, PickGatewayDispatcher dispatcher, ScheduledExecutorService retries) {
        this.anyEnabled = anyEnabled;
        this.configs = configs;
        this.transport = transport;
        this.botToken = botToken;
        this.dispatcher = dispatcher;
        this.retries = retries;
    }

    private static CustomizableThreadFactory retryThreads() {
        var threads = new CustomizableThreadFactory("discord-gateway-retry-");
        threads.setDaemon(true);
        return threads;
    }

    private volatile PickGatewayTransport.Session session;
    private volatile Health status = Health.DISABLED;
    private String connectedGuild;
    private Future<?> retry;
    private int failedStarts;

    @Override
    public synchronized void start() {
        if (session != null) return;
        cancelRetry();
        if (!anyEnabled.getAsBoolean()) { status = Health.DISABLED; return; }
        try {
            var config = configs.findFirstByOrderByIdAsc();
            if (botToken == null || botToken.isBlank() || config == null || config.getGuildId() == null
                    || !config.getGuildId().matches("[0-9]{1,32}")) {
                status = Health.MISCONFIGURED;
                return;
            }
            status = Health.CONNECTING;
            dispatcher.start();
            String guildId = config.getGuildId();
            session = transport.connect(botToken, guildId, interaction -> dispatcher.accept(guildId, interaction));
            if (session == null) { dispatcher.stop(); status = Health.FAILED; scheduleRetry(); return; }
            connectedGuild = guildId;
            failedStarts = 0;
        } catch (PickGatewayTransport.NotRetryableException refused) {
            dispatcher.stop();
            status = Health.FAILED;
            log.warn("Discord gateway cannot connect and will not retry: {}", refused.getMessage());
        } catch (RuntimeException unavailable) {
            dispatcher.stop();
            status = Health.FAILED;
            scheduleRetry();
            log.warn("Discord gateway failed to connect: {}", unavailable.getClass().getName());
        }
    }

    private void scheduleRetry() {
        int minutes = Math.min(MAX_RETRY_MINUTES, 1 << Math.min(failedStarts++, MAX_RETRY_MINUTES));
        retry = retries.schedule(this::retryFailedStart, minutes, TimeUnit.MINUTES);
        log.info("Discord gateway retries the connection in {} min", minutes);
    }

    private synchronized void retryFailedStart() {
        if (status == Health.FAILED) start();
    }

    private void cancelRetry() {
        if (retry != null) retry.cancel(false);
        retry = null;
    }

    /** Connects after a saved configuration when the gateway is down or the guild changed. */
    @TransactionalEventListener(fallbackExecution = true)
    public synchronized void onConfigSaved(DiscordGlobalConfigSavedEvent saved) {
        if (!anyEnabled.getAsBoolean()) return;
        var config = configs.findFirstByOrderByIdAsc();
        String guildId = config == null ? null : config.getGuildId();
        var health = health();
        if (session != null && health != Health.FAILED && health != Health.STOPPED && java.util.Objects.equals(guildId, connectedGuild)) return;
        stop();
        start();
    }

    @Override
    public synchronized void stop() {
        cancelRetry();
        failedStarts = 0;
        dispatcher.stop();
        if (session == null) { status = Health.STOPPED; return; }
        try {
            session.close();
            session = null;
            connectedGuild = null;
            status = Health.STOPPED;
        } catch (RuntimeException unavailable) {
            status = Health.FAILED;
            log.warn("Discord gateway failed to close: {}", unavailable.getClass().getName());
        }
    }

    /** Also covers a gateway that never connected, for which the container skips {@link #stop()}. */
    @Override
    public synchronized void destroy() {
        if (session != null || retry != null) stop();
        retries.shutdownNow();
    }

    @Override
    public synchronized boolean isRunning() { return session != null; }

    /** Does not wait for a running connection attempt. */
    public Health health() {
        var current = session;
        if (current == null || status == Health.FAILED) return status;
        var connection = current.state();
        if (connection == null) return Health.CONNECTING;
        return switch (connection) {
            case CONNECTING -> Health.CONNECTING;
            case CONNECTED -> Health.CONNECTED;
            case RECONNECTING -> Health.RECONNECTING;
            case STOPPED -> Health.STOPPED;
        };
    }

    public enum Health { DISABLED, MISCONFIGURED, CONNECTING, CONNECTED, RECONNECTING, STOPPED, FAILED }
}
