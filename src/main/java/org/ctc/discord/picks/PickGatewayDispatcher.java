package org.ctc.discord.picks;

import java.time.Clock;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.ctc.backup.lock.ImportLockService;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
public class PickGatewayDispatcher {
    private final PickGatewaySettings settings;
    private final PickGatewayInteractionHandler handler;
    private final ImportLockService imports;
    private final Clock clock;
    private final LongSupplier epoch;
    private final Predicate<String> enabled;
    private final java.util.concurrent.Semaphore publicSlots;
    private volatile ThreadPoolTaskExecutor executor;

    public PickGatewayDispatcher(PickGatewaySettings settings, PickGatewayInteractionHandler handler, ImportLockService imports,
                                 Clock clock, LongSupplier epoch) {
        this(settings, handler, imports, clock, epoch, command -> true);
    }

    public PickGatewayDispatcher(PickGatewaySettings settings, PickGatewayInteractionHandler handler, ImportLockService imports,
                                 Clock clock, LongSupplier epoch, Predicate<String> enabled) {
        this(settings, handler, imports, clock, epoch, enabled, new java.util.concurrent.Semaphore(Math.max(1, settings.getWorkers() - 1)));
    }

    public synchronized void start() {
        if (executor != null) return;
        if (settings.getWorkers() < 1 || settings.getWorkers() > 8
                || settings.getQueueCapacity() < 1 || settings.getQueueCapacity() > 256) {
            throw new IllegalArgumentException("Picks workers or queue capacity are outside supported bounds");
        }
        var pool = new DiscardingPool();
        pool.setCorePoolSize(settings.getWorkers());
        pool.setMaxPoolSize(settings.getWorkers());
        pool.setQueueCapacity(settings.getQueueCapacity());
        pool.setThreadNamePrefix("discord-picks-");
        pool.setDaemon(true);
        pool.initialize();
        executor = pool;
    }

    public synchronized void stop() {
        var pool = executor;
        executor = null;
        if (pool != null) pool.shutdown();
    }

    public void accept(String expectedGuild, PickGatewayInteraction interaction) {
        if (!belongsToReporting(interaction) || interaction.createdAt() == null) return;
        if (!clock.instant().isBefore(interaction.createdAt().plusSeconds(3))) {
            warnStale(interaction.createdAt());
            return;
        }
        // Installations sharing one bot token all receive every server's interactions; only the configured one answers.
        if (interaction.guildId() != null && !interaction.guildId().equals(expectedGuild)) return;
        var pool = executor;
        if (interaction.kind() == PickGatewayInteraction.Kind.AUTOCOMPLETE) {
            autocomplete(expectedGuild, interaction, pool);
            return;
        }
        var reply = new PickGatewayReply(interaction.response(), clock, interaction.createdAt(), epoch,
                task -> {
                    if (pool == null || executor != pool) throw new java.util.concurrent.RejectedExecutionException();
                    pool.execute(task);
                });
        if (expectedGuild == null || !expectedGuild.equals(interaction.guildId())) {
            reply.replyPrivate(feature(interaction) + " unavailable in this channel.");
        } else if (pool == null || !enabled.test(command(interaction.action()))) {
            reply.replyPrivate(feature(interaction) + " unavailable. Try again later.");
        } else if (imports.isLocked()) {
            reply.replyPrivate(isPublic(command(interaction.action())) ? feature(interaction) + " unavailable during maintenance."
                    : "A backup restore is in progress. Try again later.");
        } else {
            try {
                handler.onInteraction(interaction, reply);
            } catch (RuntimeException failure) {
                log.warn("Discord /{} interaction failed: {}", command(interaction.action()), failure.getClass().getName());
                if (!reply.isAcknowledged()) reply.replyPrivate("This request could not be completed. Try again.");
            }
        }
    }

    /**
     * Autocomplete answers on a worker so a slow lookup never stalls the gateway thread; the reply refuses choices after
     * Discord's three seconds. A failure, a full pool or an unavailable feature answers with no choices.
     */
    private void autocomplete(String expectedGuild, PickGatewayInteraction interaction, ThreadPoolTaskExecutor pool) {
        var reply = new PickGatewayReply(interaction.response(), clock, interaction.createdAt(), epoch, Runnable::run);
        if (expectedGuild == null || !expectedGuild.equals(interaction.guildId()) || pool == null
                || !enabled.test(command(interaction.action())) || imports.isLocked()) {
            reply.replyChoices(java.util.List.of());
            return;
        }
        if (!publicSlots.tryAcquire()) {
            reply.replyChoices(java.util.List.of());
            return;
        }
        try {
            pool.execute(new PickGatewayTask(() -> {
                try {
                    if (clock.instant().isBefore(interaction.createdAt().plusSeconds(3))) handler.onInteraction(interaction, reply);
                } catch (RuntimeException failure) {
                    log.warn("Discord autocomplete failed: {}", failure.getClass().getName());
                    if (!reply.isAcknowledged()) reply.replyChoices(java.util.List.of());
                } finally {
                    publicSlots.release();
                }
            }, publicSlots::release));
        } catch (RuntimeException rejected) {
            publicSlots.release();
            reply.replyChoices(java.util.List.of());
        }
    }

    /** Releases what queued work holds, because a reconnect stops the pool while the limits live on. */
    private static final class DiscardingPool extends ThreadPoolTaskExecutor {
        @Override protected void cancelRemainingTask(Runnable task) {
            super.cancelRemainingTask(task);
            if (task instanceof PickGatewayTask queued) queued.discarded().run();
        }
    }

    private final java.util.concurrent.atomic.AtomicReference<java.time.Instant> lastStaleWarning = new java.util.concurrent.atomic.AtomicReference<>();

    /** Discord drops answers after three seconds; repeated stale arrivals usually mean the host clock is off. */
    private void warnStale(java.time.Instant createdAt) {
        var now = clock.instant();
        var last = lastStaleWarning.get();
        if (last != null && now.isBefore(last.plusSeconds(60)) || !lastStaleWarning.compareAndSet(last, now)) return;
        log.warn("Ignored a Discord interaction {} ms after its creation; check the host clock if this repeats",
                java.time.Duration.between(createdAt, now).toMillis());
    }

    private boolean belongsToReporting(PickGatewayInteraction interaction) {
        if (interaction == null || interaction.kind() == null || interaction.action() == null) return false;
        return interaction.kind() == PickGatewayInteraction.Kind.COMMAND || interaction.kind() == PickGatewayInteraction.Kind.AUTOCOMPLETE
                ? COMMANDS.contains(interaction.action())
                : COMMANDS.stream().anyMatch(command -> interaction.action().startsWith(prefix(command)));
    }

    private static final java.util.List<String> COMMANDS = java.util.List.of("picks", "incidents", "lineup", "roster", "stats", "teamcard");

    /** Routes an interaction to the command it belongs to, or null when it belongs to none. */
    public static String command(String action) {
        if (action == null) return null;
        return COMMANDS.stream().filter(command -> command.equals(action) || action.startsWith(prefix(command))).findFirst().orElse(null);
    }

    /** Picks, lineups and rosters edit their initial private reply; incident delivery keeps its own response mode. */
    public static boolean reusesPrivateMessage(String action) {
        String command = command(action);
        return "picks".equals(command) || "lineup".equals(command) || "roster".equals(command);
    }

    /** Commands everyone may use in every channel; they share one switch and one budget. */
    static boolean isPublic(String command) { return "stats".equals(command) || "teamcard".equals(command); }

    private static String prefix(String command) { return "ctc-" + command + ":"; }

    private static String feature(PickGatewayInteraction event) {
        return switch (String.valueOf(command(event.action()))) {
            case "incidents" -> "Incident reporting is";
            case "lineup" -> "Lineups are";
            case "roster" -> "Rosters are";
            case "stats" -> "Stats are";
            case "teamcard" -> "Team cards are";
            default -> "Picks are";
        };
    }
}
