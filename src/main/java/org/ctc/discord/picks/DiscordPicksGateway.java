package org.ctc.discord.picks;

import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.event.DiscordGlobalConfigSavedEvent;
import org.ctc.discord.repository.DiscordGlobalConfigRepository;
import org.springframework.context.SmartLifecycle;
import org.springframework.transaction.event.TransactionalEventListener;

/** The single outgoing Gateway connection; it starts when picks or stats are switched on. */
@Slf4j
public class DiscordPicksGateway implements SmartLifecycle {
    private final java.util.function.BooleanSupplier anyEnabled;
    private final DiscordGlobalConfigRepository configs;
    private final PickGatewayTransport transport;
    private final String botToken;
    private final PickGatewayDispatcher dispatcher;

    public DiscordPicksGateway(PickGatewaySettings settings, DiscordGlobalConfigRepository configs, PickGatewayTransport transport,
                               String botToken, PickGatewayDispatcher dispatcher) {
        this(settings::isEnabled, configs, transport, botToken, dispatcher);
    }

    public DiscordPicksGateway(java.util.function.BooleanSupplier anyEnabled, DiscordGlobalConfigRepository configs,
                               PickGatewayTransport transport, String botToken, PickGatewayDispatcher dispatcher) {
        this.anyEnabled = anyEnabled;
        this.configs = configs;
        this.transport = transport;
        this.botToken = botToken;
        this.dispatcher = dispatcher;
    }
    private PickGatewayTransport.Session session;
    private String connectedGuild;
    private Health status = Health.DISABLED;

    @Override
    public synchronized void start() {
        if (session != null) return;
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
            if (session == null) { dispatcher.stop(); status = Health.FAILED; return; }
            connectedGuild = guildId;
        } catch (RuntimeException unavailable) {
            dispatcher.stop();
            status = Health.FAILED;
            log.warn("Discord gateway failed to connect: {}", unavailable.getClass().getName());
        }
    }

    /** Connects after a saved configuration when the gateway is down or the guild changed. */
    @TransactionalEventListener(fallbackExecution = true)
    public synchronized void onConfigSaved(DiscordGlobalConfigSavedEvent saved) {
        if (!anyEnabled.getAsBoolean()) return;
        var config = configs.findFirstByOrderByIdAsc();
        String guildId = config == null ? null : config.getGuildId();
        if (session != null && status != Health.FAILED && java.util.Objects.equals(guildId, connectedGuild)) return;
        stop();
        start();
    }

    @Override
    public synchronized void stop() {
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

    @Override
    public synchronized boolean isRunning() { return session != null; }

    public synchronized Health health() {
        if (session == null || status == Health.FAILED) return status;
        var connection = session.state();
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
