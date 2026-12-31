package org.ctc.discord.picks;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.picks.PlannedRosterChange;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.picks.RosterChange;

/** Transient roster dialogs with the changes not sent yet, bound to one user, guild and channel; restores and expiry end them. */
public final class RosterSessionStore {
    static final String PREFIX = "ctc-roster";
    private static final int PER_USER = 3;
    private final Clock clock;
    private final LongSupplier epoch;
    private final int capacity;
    private final Map<UUID, Session> sessions = new LinkedHashMap<>();

    public RosterSessionStore(Clock clock, LongSupplier epoch, int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Session capacity must be positive");
        this.clock = clock;
        this.epoch = epoch;
        this.capacity = capacity;
    }

    synchronized Session create(RosterActor actor) {
        sessions.values().removeIf(session -> !live(session) || session.belongsTo(actor.guildId(), actor.channelId(), actor.userId()));
        var own = sessions.values().stream().filter(session -> session.actor.userId().equals(actor.userId())).toList();
        if (own.size() >= PER_USER) sessions.remove(own.getFirst().id);
        if (sessions.size() >= capacity) throw new RetryLaterException("Rosters are busy. Try again shortly.");
        var session = new Session(actor, clock.instant().plusSeconds(1800));
        sessions.put(session.id, session);
        return session;
    }

    <T> T withAction(PickGatewayInteraction event, BiFunction<Session, Action, T> operation) {
        String[] parts = event.action().split(":", -1);
        Session session;
        try {
            if (parts.length != 3 || !PREFIX.equals(parts[0])) throw new ExpiredException();
            synchronized (this) { session = sessions.get(UUID.fromString(parts[1])); }
        } catch (IllegalArgumentException invalid) { throw new ExpiredException(); }
        if (session == null) throw new ExpiredException();
        if (!session.lock.tryLock()) throw new RetryLaterException("This dialog is busy. Try again shortly.");
        try {
            var action = session.actions.get(parts[2]);
            if (!live(session) || !session.belongsTo(event.guildId(), event.channelId(), event.userId())
                    || action != null && action.kind() != event.kind()) throw new ExpiredException();
            if (action == null) throw new UsedException();
            return operation.apply(session, action);
        } finally { session.lock.unlock(); }
    }

    private boolean live(Session session) { return session.actor.generation() == epoch.getAsLong() && clock.instant().isBefore(session.expires); }

    static final class ExpiredException extends BusinessRuleException {
        ExpiredException() { super("This dialog expired or was reset. Use /roster to start again."); }
    }

    /** The dialog is live, but its message was replaced since this control was shown. */
    static final class UsedException extends BusinessRuleException {
        UsedException() { super("This button or menu was already used. Go on with the latest message."); }
    }

    static final class Session {
        final ReentrantLock lock = new ReentrantLock();
        final UUID id = UUID.randomUUID();
        final RosterActor actor;
        final Instant expires;
        final Map<String, Action> actions = new HashMap<>();
        private final List<PlannedRosterChange> planned = new ArrayList<>();
        private UUID batch = UUID.randomUUID();
        /** The typed driver while similar existing ones are offered. */
        LineupPayload.Entry typed;
        /** The PSN IDs of the offered drivers by driver ID. */
        Map<String, String> psnIds = Map.of();

        Session(RosterActor actor, Instant expires) { this.actor = actor; this.expires = expires; }

        private boolean belongsTo(String guild, String channel, String user) {
            return Objects.equals(actor.guildId(), guild) && Objects.equals(actor.channelId(), channel) && Objects.equals(actor.userId(), user);
        }

        List<PlannedRosterChange> planned() { return List.copyOf(planned); }

        List<RosterChange> changes() { return planned.stream().map(PlannedRosterChange::change).toList(); }

        /** Identifies the planned changes, so that a repeated sending of the same ones stores nothing twice. */
        UUID batch() { return batch; }

        /** The latest change of a driver counts. Returns the one that it replaces. */
        Optional<PlannedRosterChange> plan(PlannedRosterChange change) {
            var earlier = planned.stream().filter(other -> other.change().sameDriver(change.change())).findFirst();
            earlier.ifPresent(planned::remove);
            planned.add(change);
            batch = UUID.randomUUID();
            return earlier;
        }

        void clearPlanned() { planned.clear(); batch = UUID.randomUUID(); }

        String action(Action action) {
            if (actions.size() >= 12) throw new IllegalStateException("Too many active dialog actions");
            String nonce = UUID.randomUUID().toString();
            actions.put(nonce, action);
            return PREFIX + ":" + id + ":" + nonce;
        }

        /** Opening a modal keeps the message's controls, because Discord does not report a closed modal. */
        String modalAction(String name, List<PickGatewayModal.Option> options) {
            actions.values().removeIf(action -> action.kind() == PickGatewayInteraction.Kind.MODAL);
            return action(new Action(name, PickGatewayInteraction.Kind.MODAL, 0, options));
        }

        void clearActions() { actions.clear(); }

        @Override public String toString() { return "RosterSession[transient]"; }
    }

    /** {@code options} are the choices the message offered, the only ones an answer may name. */
    record Action(String name, PickGatewayInteraction.Kind kind, int page, List<PickGatewayModal.Option> options) {
        Action { options = List.copyOf(options); }
    }
}
