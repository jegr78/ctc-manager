package org.ctc.discord.picks;

import static org.ctc.discord.picks.PickGatewayInteraction.Kind.*;
import static org.ctc.discord.picks.PickInteractionViews.escape;
import static org.ctc.discord.picks.PickInteractionViews.optionLabel;
import static org.ctc.discord.picks.PickInteractionViews.send;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.ctc.discord.DiscordTimestamps;
import org.ctc.discord.picks.LineupSessionStore.Action;
import org.ctc.discord.picks.LineupSessionStore.Session;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.lineups.LineupReceipt;
import org.ctc.domain.lineups.LineupTarget;
import org.ctc.domain.lineups.LineupView;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.service.DriverSearchService;
import org.ctc.domain.service.LineupSubmissionService;
import org.ctc.domain.service.LineupTargetService;
import org.ctc.domain.service.PickAccessService;
import org.springframework.stereotype.Component;

/** The private /lineup dialog: choose a leg, pick the organisation's drivers, propose new ones, review and confirm. */
@Component
@RequiredArgsConstructor
public class LineupInteractionHandler implements PickGatewayInteractionHandler {
    static final int TARGETS_PER_PAGE = 5;
    static final int DRIVERS_PER_PAGE = 25;
    private final PickAccessService access;
    private final LineupTargetService targets;
    private final LineupSubmissionService submissions;
    private final DriverSearchService search;
    private final LineupSessionStore sessions;

    @Override
    public void onInteraction(PickGatewayInteraction event, PickGatewayReply reply) {
        if (event.kind() == BUTTON) {
            try {
                boolean opened = sessions.withAction(event, (session, action) -> {
                    if (!action.name().equals("open-new")) return false;
                    reply.openModal(new PickGatewayModal(session.modalAction("new"), "New driver", List.of(
                            new PickGatewayModal.Text("psn", "PSN ID", false, "", 3, 16, true),
                            new PickGatewayModal.Text("name", "Display name (optional)", false, "", 0, LineupPayload.MAX_NAME, false))));
                    return true;
                });
                if (opened) return;
            } catch (RetryLaterException busy) {
                reply.replyPrivate(busy.getMessage());
                return;
            } catch (BusinessRuleException expired) {
                reply.replyPrivate("This dialog expired or was reset. Use /lineup to start again.");
                return;
            }
        }
        reply.deferPrivate(continuation -> {
            try {
                var channel = access.authorizeChannel(event.guildId(), event.channelId(), event.userId());
                if (event.kind() == COMMAND) {
                    var rows = targets.list(channel);
                    if (rows.isEmpty()) { continuation.replyPrivate("No races accept lineups in this channel right now."); return; }
                    targetPage(sessions.create(event), rows, 0, continuation);
                } else {
                    sessions.withAction(event, (session, action) -> { handle(event, session, action, channel, continuation); return true; });
                }
            } catch (org.ctc.domain.picks.TeamRoleRequiredException missingRole) {
                continuation.replyPrivate(missingRole.getMessage() + ".");
            } catch (RetryLaterException later) {
                continuation.notice(later.getMessage());
            } catch (BusinessRuleException denied) {
                continuation.replyPrivate("Lineups changed or are unavailable. Use /lineup to reload the current submission.");
            }
        });
    }

    private void handle(PickGatewayInteraction event, Session session, Action action, ChannelPickActor channel, PickGatewayResponse.Continuation reply) {
        switch (action.name()) {
            case "targets" -> targetPage(session, targets.list(channel), action.page(), reply);
            case "target" -> {
                String value = one(event, "selection");
                var chosen = action.targets().stream().filter(row -> key(row).equals(value)).findFirst()
                        .orElseThrow(() -> new BusinessRuleException("Invalid target"));
                session.raceId = chosen.raceId();
                session.teamId = chosen.teamId();
                showStatus(session, targets.load(channel, session.raceId, session.teamId), reply);
            }
            case "view" -> showStatus(session, targets.load(channel, session.raceId, session.teamId), reply);
            case "edit" -> {
                var view = targets.load(channel, session.raceId, session.teamId);
                if (!view.target().editable()) { showStatus(session, view, reply); return; }
                start(session, view);
                session.selected.clear();
                if (view.current() != null) view.current().entries().forEach(entry -> session.select(listed(session, LineupChoice.of(entry, "in this lineup"))));
                drivers(session, 0, "", reply);
            }
            case "page" -> drivers(session, action.page(), "", reply);
            case "drivers" -> {
                var page = action.choices();
                var chosen = new HashSet<>(event.values().getOrDefault("selection", List.of()));
                var previous = new java.util.LinkedHashMap<>(session.selected);
                page.forEach(choice -> session.selected.remove(choice.key()));
                page.stream().filter(choice -> chosen.contains(choice.key())).forEach(session::select);
                String note = "";
                if (session.count() > session.size) {
                    session.selected.clear();
                    session.selected.putAll(previous);
                    note = full(session);
                }
                drivers(session, action.page(), note, reply);
            }
            case "new" -> {
                String psn = one(event, "psn").strip();
                String name = event.values().getOrDefault("name", List.of("")).getFirst();
                if (session.count() >= session.size) { drivers(session, 0, full(session), reply); return; }
                var found = search.search(psn);
                if (found.exact() != null) { drivers(session, 0, choose(session, existing(found.exact())), reply); return; }
                session.typed = null;
                String invalid = "";
                try {
                    session.typed = LineupChoice.of(LineupPayload.Entry.proposal(psn, name), "new driver");
                } catch (IllegalArgumentException rejected) {
                    invalid = escape(rejected.getMessage()) + ".";
                }
                if (!found.similar().isEmpty()) matches(session, psn, found.similar(), reply);
                else drivers(session, 0, session.typed == null ? invalid : propose(session), reply);
            }
            case "match" -> {
                String value = one(event, "selection");
                var chosen = action.choices().stream().filter(choice -> choice.key().equals(value)).findFirst()
                        .orElseThrow(() -> new BusinessRuleException("Invalid driver"));
                drivers(session, 0, choose(session, chosen), reply);
            }
            case "add-typed" -> drivers(session, 0, propose(session), reply);
            case "clear-new" -> {
                session.selected.values().removeIf(choice -> choice.driverId() == null);
                drivers(session, 0, "New drivers removed.", reply);
            }
            case "review" -> review(session, "", reply);
            case "confirm" -> confirm(session, channel, reply);
            case "next-leg" -> {
                var next = targets.nextLeg(channel, session.raceId, session.teamId).orElse(null);
                if (next == null) { reply.replyPrivate("The next race does not accept lineups right now. Use /lineup to choose another race."); return; }
                var view = targets.load(channel, next.raceId(), next.teamId());
                var carried = new ArrayList<>(session.selected.values());
                session.raceId = next.raceId();
                session.teamId = next.teamId();
                start(session, view);
                session.selected.clear();
                carried.forEach(choice -> session.select(listed(session, choice)));
                review(session, "Prefilled with the lineup of the previous race.", reply);
            }
            default -> throw new BusinessRuleException("Invalid dialog stage");
        }
    }

    /** The choice under which the dialog lists this driver, else the given one. */
    private static LineupChoice listed(Session session, LineupChoice wanted) {
        return session.choices.stream().filter(choice -> choice.key().equals(wanted.key())).findFirst().orElse(wanted);
    }

    private static LineupChoice existing(DriverSearchService.Hit hit) {
        return new LineupChoice(hit.driverId(), hit.psnId(), hit.displayName(), hit.label());
    }

    /** Selects an existing driver unless he may not race for the team, and returns the note for the driver list. */
    private String choose(Session session, LineupChoice choice) {
        if (session.selected.containsKey(choice.key())) return escape(choice.psnId()) + " is already in the lineup.";
        if (session.count() >= session.size) return full(session);
        var refusal = targets.refusal(session.raceId, session.teamId, choice.driverId());
        if (refusal.isPresent()) return escape(refusal.get()) + ".";
        session.select(listed(session, choice));
        return escape(choice.psnId()) + " is already registered and was selected.";
    }

    private static String propose(Session session) {
        var typed = session.typed;
        if (session.selected.containsKey(typed.key())) return escape(listed(session, typed).psnId()) + " is already in the lineup.";
        var earlier = listed(session, typed);
        String name = typed.displayName() != null ? typed.displayName() : earlier.displayName();
        session.unlist(typed.key());
        session.select(LineupChoice.of(LineupPayload.Entry.proposal(typed.psnId(), name), "new driver"));
        return "New driver added. Management registers new drivers when applying the lineup.";
    }

    private static String full(Session session) { return "A lineup has at most " + session.size + " drivers. Remove a driver first."; }

    private void matches(Session session, String text, List<DriverSearchService.Hit> similar, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        var choices = similar.stream().map(LineupInteractionHandler::existing).toList();
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (session.typed != null) buttons.add(button(session, "add-typed", "Add " + session.typed.psnId() + " as a new driver"));
        buttons.add(button(session, "page", "Back to the drivers"));
        send(reply, escape(session.label) + "\nThese drivers already exist and match " + escape(text)
                        + ". Choose the driver if he is one of them. Nothing has been added yet."
                        + (similar.size() < DriverSearchService.LIMIT ? "" : " Type more of the name to narrow the list."), buttons,
                new PickGatewayMessage.Selection(session.action(new Action("match", SELECT, 0, List.of(), choices)), "Choose a driver",
                        choices.stream().map(choice -> new PickGatewayModal.Option(optionLabel(choice.label()), choice.key())).toList()));
    }

    private void start(Session session, LineupView view) {
        session.version = view.target().version();
        session.size = view.lineupSize();
        session.label = view.target().label();
        session.choices = view.choices();
        session.request = java.util.UUID.randomUUID();
    }

    private void confirm(Session session, ChannelPickActor channel, PickGatewayResponse.Continuation reply) {
        if (session.count() == 0) { review(session, "Choose at least one driver.", reply); return; }
        LineupReceipt receipt;
        try {
            var actor = access.authorizeLineupTarget(channel, session.raceId, session.teamId);
            if (actor.channel() == null || actor.channel().generation() != session.generation) throw new BusinessRuleException("This dialog was reset");
            receipt = submissions.submit(session.raceId, session.teamId, session.version, session.request, actor,
                    new LineupPayload(session.size, session.entries()), session.count() < session.size);
        } catch (BusinessRuleException | IllegalArgumentException rejected) {
            review(session, "Not saved: " + escape(rejected.getMessage()), reply);
            return;
        }
        session.clearActions();
        session.version = receipt.version();
        var text = new StringBuilder(escape(session.label)).append("\nSaved revision ").append(receipt.revisionNumber())
                .append(", ").append(DiscordTimestamps.fullDateTime(receipt.submittedAt())).append(" by ").append(author(receipt.actorId())).append('\n')
                .append(lines(session.entries()));
        text.append("\nUse /lineup to see or change your lineup.");
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (hasNextLeg(session, channel)) buttons.add(button(session, "next-leg", "Use this lineup for the next race"));
        buttons.add(button(session, "targets", "Choose another race"));
        send(reply, text.toString(), buttons, null);
    }

    /** The lineup is already saved here, so a failed lookup only costs the button. */
    private boolean hasNextLeg(Session session, ChannelPickActor channel) {
        try {
            return targets.nextLeg(channel, session.raceId, session.teamId).isPresent();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void showStatus(Session session, LineupView view, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        session.label = view.target().label();
        var target = view.target();
        var text = new StringBuilder(escape(target.label())).append("\nStatus: ").append(target.status().getLabel())
                .append("\n").append(escape(target.reason())).append("\nDeadline: ")
                .append(target.deadline() == null ? "None" : DiscordTimestamps.fullDateTime(target.deadline()) + " · <t:" + target.deadline().getEpochSecond() + ":R>")
                .append("\nDrivers per team: ").append(view.lineupSize());
        if (view.current() == null) text.append("\nNo confirmed lineup.");
        else text.append("\n\nCurrent lineup").append(view.applied() ? " (applied by management)" : "").append(":\n").append(lines(view.current().entries()));
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (target.editable()) buttons.add(button(session, "edit", view.current() == null ? "Enter lineup" : "Replace lineup"));
        buttons.add(button(session, "view", "Refresh"));
        buttons.add(button(session, "targets", "Choose another race"));
        send(reply, text.toString(), buttons, null);
    }

    private void targetPage(Session session, List<LineupTarget> rows, int requested, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        int pages = Math.max(1, (rows.size() + TARGETS_PER_PAGE - 1) / TARGETS_PER_PAGE);
        int page = Math.max(0, Math.min(requested, pages - 1));
        var shown = rows.subList(Math.min(rows.size(), page * TARGETS_PER_PAGE), Math.min(rows.size(), page * TARGETS_PER_PAGE + TARGETS_PER_PAGE));
        var text = new StringBuilder("Lineups, page " + (page + 1) + "/" + pages + "\n");
        shown.forEach(row -> text.append(escape(row.label())).append("\n").append(row.status().getLabel()).append(": ")
                .append(escape(row.reason())).append("\n\n"));
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (page > 0) buttons.add(new PickGatewayMessage.Button(session.action(new Action("targets", BUTTON, page - 1, List.of(), List.of())), "Previous"));
        if (page + 1 < pages) buttons.add(new PickGatewayMessage.Button(session.action(new Action("targets", BUTTON, page + 1, List.of(), List.of())), "Next"));
        var selection = shown.isEmpty() ? null : new PickGatewayMessage.Selection(session.action(new Action("target", SELECT, page, shown, List.of())),
                "Choose a race", shown.stream().map(row -> new PickGatewayModal.Option(optionLabel(row.label()), key(row))).toList());
        send(reply, text.toString(), buttons, selection);
    }

    private void drivers(Session session, int requested, String note, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        int pages = Math.max(1, (session.choices.size() + DRIVERS_PER_PAGE - 1) / DRIVERS_PER_PAGE);
        int page = Math.max(0, Math.min(requested, pages - 1));
        var shown = session.choices.subList(Math.min(session.choices.size(), page * DRIVERS_PER_PAGE),
                Math.min(session.choices.size(), page * DRIVERS_PER_PAGE + DRIVERS_PER_PAGE));
        var text = new StringBuilder(escape(session.label)).append("\nChoose ").append(session.size)
                .append(" drivers. Selected ").append(session.count()).append("/").append(session.size).append(".");
        if (pages > 1) text.append(" Drivers page ").append(page + 1).append("/").append(pages).append(".");
        if (!note.isEmpty()) text.append('\n').append(note);
        if (session.count() > 0) text.append('\n').append(lines(session.entries()));
        if (session.choices.isEmpty()) text.append("\nNo drivers are known for this organisation yet. Add them with New driver.");
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (page > 0) buttons.add(new PickGatewayMessage.Button(session.action(new Action("page", BUTTON, page - 1, List.of(), List.of())), "Previous drivers"));
        if (page + 1 < pages) buttons.add(new PickGatewayMessage.Button(session.action(new Action("page", BUTTON, page + 1, List.of(), List.of())), "Next drivers"));
        buttons.add(button(session, "open-new", "New driver"));
        if (session.hasNewDrivers()) buttons.add(button(session, "clear-new", "Remove new drivers"));
        buttons.add(button(session, "review", "Review lineup"));
        var selection = shown.isEmpty() ? null : new PickGatewayMessage.Selection(session.action(new Action("drivers", SELECT, page, List.of(), shown)),
                "Select drivers", shown.stream().map(choice -> new PickGatewayModal.Option(optionLabel(choice.label()), choice.key(),
                        session.selected.containsKey(choice.key()))).toList(), 0, shown.size());
        send(reply, text.toString(), buttons, selection);
    }

    private void review(Session session, String note, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        var text = new StringBuilder(escape(session.label)).append("\nReview the lineup before confirming. Nothing has been saved.");
        if (!note.isEmpty()) text.append('\n').append(note);
        text.append('\n').append(session.count() == 0 ? "No drivers selected." : lines(session.entries()));
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (session.count() == session.size) buttons.add(button(session, "confirm", "Confirm lineup"));
        else if (session.count() > 0 && session.count() < session.size) {
            text.append("\nThis lineup has ").append(session.count()).append(" of ").append(session.size).append(" drivers.");
            buttons.add(button(session, "confirm", "Confirm with " + session.count() + " of " + session.size + " drivers"));
        }
        buttons.add(button(session, "page", "Change drivers"));
        send(reply, text.toString(), buttons, null);
    }

    static String lines(List<LineupPayload.Entry> entries) {
        var text = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            text.append(i + 1).append(". ").append(escape(entry.label())).append(entry.proposed() ? " (new driver)" : "").append('\n');
        }
        return text.toString().stripTrailing();
    }

    private static String author(String user) {
        return user != null && user.matches("[0-9]{1,20}") && !user.chars().allMatch(c -> c == '0') ? "<@" + user + ">" : "an unknown team member";
    }

    private static String key(LineupTarget target) { return target.raceId() + ":" + target.teamId(); }

    private static String one(PickGatewayInteraction event, String field) {
        var values = event.values().get(field);
        if (values == null || values.size() != 1) throw new BusinessRuleException("Invalid dialog input");
        return values.getFirst();
    }

    private static PickGatewayMessage.Button button(Session session, String action, String label) {
        return new PickGatewayMessage.Button(session.action(action, BUTTON), label);
    }
}
