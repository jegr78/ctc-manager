package org.ctc.discord.picks;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.model.PickPayload;
import org.ctc.domain.model.LobbyRulesProfile;
import org.ctc.domain.picks.HomeRaceTarget;
import org.ctc.domain.picks.PickTeamView.Choice;

public final class PickDraftSessionStore {
    private final Clock clock;
    private final LongSupplier epoch;
    private static final int PER_USER = 3;
    private final int capacity;
    private final Map<UUID, Session> sessions = new HashMap<>();

    public PickDraftSessionStore(Clock clock, LongSupplier epoch, int capacity) {
        this.clock = clock;
        this.epoch = epoch;
        if (capacity < 1) throw new IllegalArgumentException("Draft capacity must be positive");
        this.capacity = capacity;
    }

    synchronized Session create(PickGatewayInteraction event) {
        sessions.values().removeIf(session -> !live(session) || java.util.Objects.equals(session.user, event.userId())
                && java.util.Objects.equals(session.guild, event.guildId()) && java.util.Objects.equals(session.channel, event.channelId()));
        if (openDialogs(event.userId()) >= PER_USER || sessions.size() >= capacity) sessions.values().removeIf(session -> session.submitted);
        if (openDialogs(event.userId()) >= PER_USER) throw new RetryLaterException("Finish one of your open dialogs in another channel first.");
        if (sessions.size() >= capacity) throw new RetryLaterException("Picks are busy. Try again shortly.");
        var session = new Session(event.guildId(), event.channelId(), event.userId(), epoch.getAsLong(), clock.instant().plusSeconds(1800));
        sessions.put(session.id, session);
        return session;
    }

    <T> T withAction(PickGatewayInteraction event, BiFunction<Session, Action, T> operation) {
        String[] parts = event.action().split(":", -1);
        Session session;
        try {
            if (parts.length != 3 || !"ctc-picks".equals(parts[0])) throw expired();
            synchronized (this) { session = sessions.get(UUID.fromString(parts[1])); }
        } catch (IllegalArgumentException invalid) { throw expired(); }
        if (session == null) throw expired();
        if (!session.lock.tryLock()) throw new RetryLaterException("This dialog is busy. Check its current submission shortly.");
        try {
            var action = session.actions.get(parts[2]);
            if (!live(session) || !Objects.equals(session.guild, event.guildId()) || !Objects.equals(session.channel, event.channelId())
                    || !Objects.equals(session.user, event.userId()) || action == null || action.kind() != event.kind()) throw expired();
            return operation.apply(session, action);
        } finally { session.lock.unlock(); }
    }

    private long openDialogs(String user) { return sessions.values().stream().filter(session -> Objects.equals(session.user, user)).count(); }
    private boolean live(Session session) { return session.generation == epoch.getAsLong() && clock.instant().isBefore(session.expires); }
    private static BusinessRuleException expired() { return new BusinessRuleException("This dialog expired or was reset. Use /picks to start again."); }

    static final class Session {
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        final UUID id = UUID.randomUUID();
        final UUID request = UUID.randomUUID();
        final String guild;
        final String channel;
        final String user;
        final long generation;
        final Instant expires;
        final Map<String, Action> actions = new HashMap<>();
        final Map<String, List<String>> fields = new HashMap<>();
        /** A submitted dialog still answers a repeated confirmation but gives way to a new dialog. */
        volatile boolean submitted;
        UUID raceId;
        long version;
        String label;
        Choice track;
        Choice car;
        UUID entryId;
        PickPayload payload;
        LobbyRulesProfile lobbyRulesProfile = LobbyRulesProfile.LEGACY;
        org.ctc.domain.model.RaceDistanceUnit distanceUnit = org.ctc.domain.model.RaceDistanceUnit.LAPS;
        Session(String guild, String channel, String user, long generation, Instant expires) {
            this.guild = guild; this.channel = channel; this.user = user; this.generation = generation; this.expires = expires;
        }
        String action(String name, PickGatewayInteraction.Kind kind) { return action(new Action(name, kind, List.of(), List.of(), 0, "")); }
        String action(Action action) {
            if (actions.size() >= 12) throw new IllegalStateException("Too many active dialog actions");
            String nonce = UUID.randomUUID().toString(); actions.put(nonce, action);
            return "ctc-picks:" + id + ":" + nonce;
        }
        /** Opening a modal keeps the message's controls, because Discord does not report a closed modal. */
        String modalAction(String name) {
            actions.values().removeIf(action -> action.kind() == PickGatewayInteraction.Kind.MODAL);
            return action(name, PickGatewayInteraction.Kind.MODAL);
        }
        void clearActions() { actions.clear(); }
        @Override public String toString() { return "PickDraftSession[transient]"; }
    }
    record Action(String name, PickGatewayInteraction.Kind kind, List<Choice> choices, List<HomeRaceTarget> targets, int page, String query,
                  List<String> values, int weatherSlot, boolean weatherEdit) {
        Action(String name, PickGatewayInteraction.Kind kind, List<Choice> choices, List<HomeRaceTarget> targets, int page, String query) {
            this(name, kind, choices, targets, page, query, List.of(), 0, false);
        }
        Action { choices = List.copyOf(choices); targets = List.copyOf(targets); values = List.copyOf(values); }
    }
}
