package org.ctc.discord.picks;

import static org.ctc.discord.picks.DriverDialogViews.DRIVERS_PER_PAGE;
import static org.ctc.discord.picks.PickGatewayInteraction.Kind.*;
import static org.ctc.discord.picks.PickInteractionViews.escape;
import static org.ctc.discord.picks.PickInteractionViews.optionLabel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.discord.picks.RosterSessionStore.Action;
import org.ctc.discord.picks.RosterSessionStore.ExpiredException;
import org.ctc.discord.picks.RosterSessionStore.Session;
import org.ctc.discord.picks.RosterSessionStore.UsedException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.RetryLaterException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestValues;
import org.ctc.domain.picks.PlannedRosterChange;
import org.ctc.domain.picks.RosterAccessException;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.picks.RosterView;
import org.ctc.domain.picks.TeamRoleRequiredException;
import org.ctc.domain.service.DriverSearchService;
import org.ctc.domain.service.PickAccessService;
import org.ctc.domain.service.RosterRequestService;
import org.springframework.stereotype.Component;

/** The private /roster dialog: see the roster, collect changes, send them together and withdraw open requests. */
@Component
@RequiredArgsConstructor
public class RosterInteractionHandler implements PickGatewayInteractionHandler {
    /** Discord's limit for the title of a form. */
    private static final int MAX_TITLE = 45;

    private static final int LINE_LENGTH = 900;
    private final PickAccessService access;
    private final RosterRequestService requests;
    private final DriverSearchService search;
    private final RosterSessionStore sessions;

    @Override
    public void onInteraction(PickGatewayInteraction event, PickGatewayReply reply) {
        if ((event.kind() == BUTTON || event.kind() == SELECT) && opensModal(event, reply)) return;
        reply.deferPrivate(continuation -> {
            try {
                var actor = access.authorizeRoster(event.guildId(), event.channelId(), event.userId());
                if (event.kind() == COMMAND) {
                    overview(sessions.create(actor), "", continuation);
                } else {
                    sessions.withAction(event, (session, action) -> {
                        if (!actor.equals(session.actor)) throw new ExpiredException();
                        handle(event, session, action, continuation);
                        return true;
                    });
                }
            } catch (RetryLaterException | UsedException unchanged) {
                continuation.notice(unchanged.getMessage());
            } catch (TeamRoleRequiredException | RosterAccessException refused) {
                continuation.replyPrivate(reason(refused) + ".");
            } catch (ExpiredException expired) {
                continuation.replyPrivate(expired.getMessage());
            } catch (BusinessRuleException denied) {
                continuation.replyPrivate("The roster is unavailable here. Use /roster in your team's private channel.");
            }
        });
    }

    /** Opens the form behind this control or refuses it; false if the control needs no form. */
    private boolean opensModal(PickGatewayInteraction event, PickGatewayReply reply) {
        try {
            return sessions.withAction(event, (session, action) -> {
                switch (action.name()) {
                    case "open-add" -> reply.openModal(new PickGatewayModal(session.modalAction("add", List.of()), "Add driver", List.of(
                            psnField("PSN ID"),
                            new PickGatewayModal.Text("name", "Display name (optional)", false, "", 0, LineupPayload.MAX_NAME, false))));
                    case "open-rename" -> {
                        var driver = chosen(event, action);
                        reply.openModal(new PickGatewayModal(session.modalAction("rename", driver),
                                renameTitle(session.psnIds.get(driver.getFirst().value())), List.of(psnField("New PSN ID"))));
                    }
                    default -> { return false; }
                }
                return true;
            });
        } catch (BusinessRuleException refused) {
            reply.replyPrivate(refused.getMessage());
            return true;
        }
    }

    private static String renameTitle(String psnId) {
        String title = "Change PSN ID of " + psnId;
        return title.length() <= MAX_TITLE ? title : title.substring(0, MAX_TITLE - 1) + "…";
    }

    private static PickGatewayModal.Text psnField(String label) {
        return new PickGatewayModal.Text("psn", label, false, "", RosterRequestValues.MIN_PSN_ID, RosterRequestValues.MAX_PSN_ID, true);
    }

    private void handle(PickGatewayInteraction event, Session session, Action action, PickGatewayResponse.Continuation reply) {
        switch (action.name()) {
            case "overview" -> overview(session, "", reply);
            case "add" -> add(session, one(event, "psn").strip(), event.values().getOrDefault("name", List.of("")).getFirst(), reply);
            case "similar" -> plan(session, known(RosterRequestKind.ADD, event, action), reply);
            case "add-typed" -> plan(session, proposed(session.typed), reply);
            case "remove-page" -> drivers(session, "remove", "Choose the driver to remove from the roster.", action.page(), reply);
            case "remove" -> plan(session, known(RosterRequestKind.REMOVE, event, action), reply);
            case "rename-page" -> drivers(session, "open-rename", "Choose the driver whose PSN ID changed.", action.page(), reply);
            case "rename" -> plan(session, new RosterChange(RosterRequestKind.RENAME, UUID.fromString(action.options().getFirst().value()),
                    one(event, "psn").strip(), null), reply);
            case "bring-back-page" -> drivers(session, "bring-back", "Choose the driver to bring back into the roster.", action.page(), reply);
            case "bring-back" -> plan(session, known(RosterRequestKind.BRING_BACK, event, action), reply);
            case "withdraw-page" -> openRequests(session, action.page(), reply);
            case "withdraw" -> withdraw(session, chosen(event, action), reply);
            case "send" -> send(session, reply);
            case "discard" -> {
                session.clearPlanned();
                overview(session, "Your changes were discarded. Nothing was sent.", reply);
            }
            default -> throw new ExpiredException();
        }
    }

    private void add(Session session, String psnId, String displayName, PickGatewayResponse.Continuation reply) {
        var found = search.search(psnId);
        if (found.exact() != null) {
            plan(session, new RosterChange(RosterRequestKind.ADD, found.exact().driverId(), null, null), reply);
            return;
        }
        var typed = DriverDialogViews.typed(psnId, displayName);
        session.typed = typed.entry();
        if (!found.similar().isEmpty()) similar(session, psnId, found.similar(), reply);
        else if (typed.entry() == null) overview(session, refusal(typed.problem()), reply);
        else plan(session, proposed(typed.entry()), reply);
    }

    private void similar(Session session, String typed, List<DriverSearchService.Hit> similar, PickGatewayResponse.Continuation reply) {
        var view = requests.view(session.actor);
        var active = view.active().stream().map(LineupChoice::driverId).collect(Collectors.toSet());
        var offered = similar.stream().filter(hit -> !active.contains(hit.driverId())).toList();
        var text = new StringBuilder(heading(view));
        list(text, "Already in your roster", similar.stream().filter(hit -> active.contains(hit.driverId())).map(hit -> escape(hit.psnId())).toList());
        session.clearActions();
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (session.typed != null) buttons.add(button(session, "add-typed", DriverDialogViews.addTypedLabel(session.typed.psnId())));
        buttons.add(button(session, "overview", "Back"));
        if (offered.isEmpty()) {
            PickInteractionViews.send(reply, text.append("\nNothing has been added yet.").toString(), buttons, null);
            return;
        }
        var options = DriverDialogViews.options(offered);
        PickInteractionViews.send(reply, text.append('\n').append(DriverDialogViews.similarText(typed, similar)).toString(), buttons,
                new PickGatewayMessage.Selection(session.action(new Action("similar", SELECT, 0, options)), "Choose a driver", options));
    }

    private void plan(Session session, RosterChange change, PickGatewayResponse.Continuation reply) {
        String note = "";
        try {
            var others = session.changes().stream().filter(other -> !other.sameDriver(change));
            var replaced = session.plan(requests.plan(session.actor, Stream.concat(others, Stream.of(change)).toList()));
            if (replaced.isPresent()) note = "This replaces your earlier change for " + escape(replaced.get().driver()) + ".";
        } catch (BusinessRuleException refused) {
            note = refusal(escape(refused.getMessage()) + ".");
        }
        overview(session, note, reply);
    }

    /** The changes stay until the new overview is ready, so that a repeated click after a failure sends the same batch. */
    private void send(Session session, PickGatewayResponse.Continuation reply) {
        int count = session.planned().size();
        try {
            requests.send(session.actor, session.batch(), session.changes());
        } catch (RetryLaterException later) {
            throw later;
        } catch (BusinessRuleException refused) {
            overview(session, refusal("Not sent: " + escape(reason(refused)) + "."), reply);
            return;
        }
        var view = requests.view(session.actor);
        session.clearPlanned();
        overview(session, view, counted(count, "change") + " sent. Management decides about " + (count == 1 ? "it." : "them."), reply);
    }

    private void withdraw(Session session, List<PickGatewayModal.Option> chosen, PickGatewayResponse.Continuation reply) {
        int withdrawn;
        try {
            withdrawn = requests.withdraw(session.actor, chosen.stream().map(option -> UUID.fromString(option.value())).collect(Collectors.toSet()));
        } catch (RetryLaterException later) {
            throw later;
        } catch (BusinessRuleException refused) {
            overview(session, refusal("Not withdrawn: " + escape(reason(refused)) + "."), reply);
            return;
        }
        String note = withdrawn == 0 ? "Nothing was withdrawn. The chosen requests are no longer open."
                : counted(withdrawn, "request") + " withdrawn." + (withdrawn < chosen.size() ? " The others are no longer open." : "");
        overview(session, note, reply);
    }

    private void overview(Session session, String note, PickGatewayResponse.Continuation reply) {
        overview(session, requests.view(session.actor), note, reply);
    }

    private void overview(Session session, RosterView view, String note, PickGatewayResponse.Continuation reply) {
        session.clearActions();
        var planned = session.planned();
        boolean full = planned.size() >= RosterRequestService.MAX_CHANGES;
        var text = new StringBuilder(heading(view));
        list(text, "Active", view.active().isEmpty() ? List.of("nobody") : psnIds(view.active()));
        list(text, "No longer active", psnIds(view.former()));
        list(text, "Waiting for approval", view.open().stream().map(request -> escape(request.words())).toList());
        view.rejected().forEach(request -> text.append("\nRejected: ").append(escape(request.words()))
                .append(" (").append(escape(request.reason().replaceAll("\\s+", " "))).append(')'));
        if (!planned.isEmpty()) text.append("\n\nYour changes, not sent yet:");
        planned.forEach(change -> text.append('\n').append(line(change)));
        if (!note.isEmpty()) text.append("\n\n").append(note);
        if (full) text.append("\n\nYou have ").append(planned.size()).append(" changes. Send or discard them before you add more.");

        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (!full) {
            buttons.add(button(session, "open-add", "Add driver"));
            if (!view.active().isEmpty()) buttons.add(button(session, "remove-page", "Remove driver"));
            if (!view.active().isEmpty() || !view.former().isEmpty()) buttons.add(button(session, "rename-page", "Change PSN ID"));
            if (!view.former().isEmpty()) buttons.add(button(session, "bring-back-page", "Bring back driver"));
        }
        if (!view.open().isEmpty()) buttons.add(button(session, "withdraw-page", "Withdraw request"));
        if (!planned.isEmpty()) {
            buttons.add(new PickGatewayMessage.Button(action(session, "send", 0), "Send " + counted(planned.size(), "change"), 1));
            buttons.add(new PickGatewayMessage.Button(action(session, "discard", 0), "Discard", 1));
        }
        PickInteractionViews.send(reply, text.toString(), buttons, null);
    }

    private void drivers(Session session, String select, String question, int page, PickGatewayResponse.Continuation reply) {
        var view = requests.view(session.actor);
        var active = view.active().stream().map(driver -> option(driver, null));
        var former = view.former().stream().map(driver -> option(driver, "No longer active"));
        session.psnIds = Stream.concat(view.active().stream(), view.former().stream())
                .collect(Collectors.toMap(driver -> driver.driverId().toString(), LineupChoice::psnId));
        var options = switch (select) {
            case "remove" -> active.toList();
            case "bring-back" -> view.former().stream().map(driver -> option(driver, null)).toList();
            default -> Stream.concat(active, former).sorted(Comparator.comparing(PickGatewayModal.Option::label, String.CASE_INSENSITIVE_ORDER)).toList();
        };
        choose(session, view, new Question(select, question, "Choose a driver", false), options, page, reply);
    }

    private void openRequests(Session session, int page, PickGatewayResponse.Continuation reply) {
        var view = requests.view(session.actor);
        choose(session, view, new Question("withdraw", "Choose the requests to withdraw. They are withdrawn at once.", "Choose requests", true),
                view.open().stream().map(request -> new PickGatewayModal.Option(optionLabel(request.words()), request.id().toString())).toList(), page, reply);
    }

    private record Question(String select, String text, String placeholder, boolean several) { }

    private void choose(Session session, RosterView view, Question question, List<PickGatewayModal.Option> all, int requested,
                        PickGatewayResponse.Continuation reply) {
        if (all.isEmpty()) { overview(session, view, "", reply); return; }
        session.clearActions();
        var page = DriverDialogViews.page(all, requested, DRIVERS_PER_PAGE);
        String pages = question.select().equals("open-rename") ? "rename-page" : question.select() + "-page";
        var buttons = new ArrayList<PickGatewayMessage.Button>();
        if (page.hasPrevious()) buttons.add(new PickGatewayMessage.Button(action(session, pages, page.index() - 1), "Previous"));
        if (page.hasNext()) buttons.add(new PickGatewayMessage.Button(action(session, pages, page.index() + 1), "Next"));
        buttons.add(button(session, "overview", "Back"));
        PickInteractionViews.send(reply, heading(view) + "\n" + question.text()
                        + (page.count() > 1 ? " Page " + (page.index() + 1) + "/" + page.count() + "." : ""), buttons,
                new PickGatewayMessage.Selection(session.action(new Action(question.select(), SELECT, page.index(), page.rows())),
                        question.placeholder(), page.rows(), 1, question.several() ? page.rows().size() : 1));
    }

    private static PickGatewayModal.Option option(LineupChoice driver, String description) {
        return new PickGatewayModal.Option(optionLabel(driver.label()), driver.key(), false, description);
    }

    private static String heading(RosterView view) { return escape(view.team()) + " · " + escape(view.season()); }

    private static List<String> psnIds(List<LineupChoice> drivers) { return drivers.stream().map(driver -> escape(driver.psnId())).toList(); }

    /** Breaks a long list between two entries, because a message that is too long is cut at a line break. */
    private static void list(StringBuilder text, String label, List<String> entries) {
        if (entries.isEmpty()) return;
        text.append('\n').append(label).append(": ").append(entries.getFirst());
        int length = entries.getFirst().length();
        for (var entry : entries.subList(1, entries.size())) {
            boolean wrap = length + entry.length() > LINE_LENGTH;
            text.append(wrap ? ",\n" : ", ").append(entry);
            length = wrap ? entry.length() : length + entry.length() + 2;
        }
    }

    private static String line(PlannedRosterChange planned) {
        var kind = planned.change().kind();
        String words = escape(kind.getVerb() + " " + planned.driver()), note = escape(planned.note());
        return switch (kind) {
            case ADD, BRING_BACK -> "+ " + words + " (" + note + ")";
            case REMOVE -> "- " + words + ": " + note;
            case RENAME -> "~ " + words + ": " + note;
        };
    }

    private static String refusal(String text) { return "**" + text + "**"; }

    private static String counted(int count, String what) { return count + " " + what + (count == 1 ? "" : "s"); }

    private static String reason(BusinessRuleException refused) {
        return refused instanceof TeamRoleRequiredException ? "You need your team's Discord role to manage the roster" : refused.getMessage();
    }

    private static RosterChange known(RosterRequestKind kind, PickGatewayInteraction event, Action action) {
        return new RosterChange(kind, UUID.fromString(chosen(event, action).getFirst().value()), null, null);
    }

    private static RosterChange proposed(LineupPayload.Entry typed) {
        return new RosterChange(RosterRequestKind.ADD, null, typed.psnId(), typed.displayName());
    }

    /** The chosen ones of the offered options, at least one. */
    private static List<PickGatewayModal.Option> chosen(PickGatewayInteraction event, Action action) {
        var values = event.values().getOrDefault("selection", List.of());
        var chosen = action.options().stream().filter(option -> values.contains(option.value())).toList();
        if (chosen.isEmpty()) throw new ExpiredException();
        return chosen;
    }

    private static String one(PickGatewayInteraction event, String field) {
        var values = event.values().get(field);
        if (values == null || values.size() != 1) throw new ExpiredException();
        return values.getFirst();
    }

    private static PickGatewayMessage.Button button(Session session, String action, String label) {
        return new PickGatewayMessage.Button(action(session, action, 0), label);
    }

    private static String action(Session session, String name, int page) {
        return session.action(new Action(name, BUTTON, page, List.of()));
    }
}
