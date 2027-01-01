package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.RosterRequestValues;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.RosterAssessor.Assessment;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.ctc.domain.service.RosterService.Removal;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Decides the roster requests of the teams. Every decision has its own transaction under the season lock and judges the
 * request again. A refusal throws BusinessRuleException and leaves the request open.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RosterDecisionService {

	private final PickWriteExecutor writes;
	private final PickSessionEpoch epoch;
	private final DriverTransferService transfers;
	private final RosterAssessor assessor;
	private final RosterService rosters;
	private final DriverAccountService accounts;
	private final DriverService driverService;
	private final DriverMatchingService matching;
	private final RosterRequestRepository requests;
	private final DriverRepository drivers;
	private final SeasonDriverRepository registrations;
	private final EntityManager entityManager;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	/** A request with the token of the assessment the admin saw. */
	public record Shown(UUID requestId, String token) {}

	/** The number of approved requests and why the others were not, each text once. */
	public record Outcome(int done, List<String> notes) {}

	/** The message for the admin; {@code decided} is false if the request stays open and needs another step. */
	public record Approval(boolean decided, String message) {}

	/** Approves the requests that need no decision of their own. One that is refused does not stop the others. */
	public Outcome approveAll(List<Shown> shown, ManagementPickActor actor) {
		var approved = new ArrayList<UUID>();
		var notes = new ArrayList<String>();
		try {
			for (var each : shown) {
				try {
					decide(each.requestId(), actor, request -> {
						var now = assessAsShown(request, each.token());
						if (now.state() == State.MOVE || now.state() == State.NEW_SIMILAR) {
							throw new BusinessRuleException(name(request) + ": decide this request on its own");
						}
						return approve(request, now, false, null, null, actor);
					});
					approved.add(each.requestId());
				} catch (BusinessRuleException refused) {
					notes.add(note(each.requestId(), refused.getMessage()));
				}
			}
		} finally {
			announce(approved);
		}
		return new Outcome(approved.size(), notes.stream().distinct().toList());
	}

	/**
	 * Approves one request. Linking a driver of another organisation only stores the link, because the move needs a
	 * confirmation of its own.
	 *
	 * @param link      an existing driver to use for a new one, or null
	 * @param create    whether to create a new driver although similar names exist
	 * @param movedFrom the team the confirmed move named, or null
	 * @param account   the Discord account to link with a driver who joins, blank or null for none
	 */
	public Approval approve(Shown shown, UUID link, boolean create, UUID movedFrom, String account, ManagementPickActor actor) {
		String chosen = account == null || account.isBlank() ? null : account;
		var approval = decide(shown.requestId(), actor, request -> {
			var now = assessAsShown(request, shown.token());
			return link == null ? new Approval(true, approve(request, now, create, movedFrom, chosen, actor)) : link(request, now, link, chosen, actor);
		});
		if (approval.decided()) announce(List.of(shown.requestId()));
		return approval;
	}

	/** Rejects the request if it would still do what the admin saw. The team reads the reason. */
	public void reject(Shown shown, String reason, ManagementPickActor actor) {
		String why = reason == null ? "" : reason.strip();
		if (why.isEmpty() || why.length() > RosterRequestValues.MAX_REASON) {
			throw new BusinessRuleException("Enter a reason of 1 to " + RosterRequestValues.MAX_REASON + " characters");
		}
		decide(shown.requestId(), actor, request -> {
			assessAsShown(request, shown.token());
			request.setReason(why);
			return settle(request, RosterRequestStatus.REJECTED, actor);
		});
		announce(List.of(shown.requestId()));
	}

	/** Closes a request with nothing left to do. The team gets no message. */
	public void close(UUID requestId, ManagementPickActor actor) {
		decide(requestId, actor, request -> {
			if (assess(request).state() != State.DONE) {
				throw new BusinessRuleException(name(request) + ": this request is not done yet. Approve or reject it");
			}
			return settle(request, RosterRequestStatus.CLOSED, actor);
		});
	}

	private <T> T decide(UUID requestId, ManagementPickActor actor, Function<RosterRequest, T> decision) {
		LineupSubmissionService.managementActor(actor);
		return writes.executeReadCommitted(() -> {
			epoch.requireCurrent(actor);
			var request = requests.findById(requestId).orElseThrow(() -> new BusinessRuleException("This roster request no longer exists"));
			transfers.lockSeason(request.getSeason().getId(), RosterRequestService.CHANGED);
			entityManager.refresh(request);
			if (request.getStatus() != RosterRequestStatus.OPEN) throw new BusinessRuleException(name(request) + ": this request is no longer open");
			return decision.apply(request);
		}, RosterRequestService.CHANGED);
	}

	/** A lock conflict can come before the request was judged, so its text names nobody. */
	private String note(UUID requestId, String refusal) {
		return RosterRequestService.CHANGED.equals(refusal)
				? requests.findWithDriverById(requestId).map(request -> name(request) + ": " + refusal).orElse(refusal) : refusal;
	}

	private Assessment assessAsShown(RosterRequest request, String token) {
		var now = assess(request);
		if (!now.token().equals(token)) throw new BusinessRuleException(name(request) + ": the situation changed, check it again");
		return now;
	}

	private Assessment assess(RosterRequest request) {
		return assessor.assess(request.getSeason(), request.getTeam(), RosterChange.of(request));
	}

	private Approval link(RosterRequest request, Assessment now, UUID link, String account, ManagementPickActor actor) {
		if (now.state() != State.NEW && now.state() != State.NEW_SIMILAR) {
			throw new BusinessRuleException(name(request) + ": only a new driver can be linked to an existing one");
		}
		request.setDriver(drivers.findById(link).orElseThrow(() ->
				new BusinessRuleException("The linked driver for " + request.getPsnId() + " no longer exists")));
		var linked = assess(request);
		if (linked.state() != State.MOVE) return new Approval(true, approve(request, linked, false, null, account, actor));
		log.info("Linked roster request {} to driver {}", request.getId(), link);
		return new Approval(false, "The request now names the linked driver and stays open. Confirm the move first: " + linked.text()
				+ (account == null ? "" : ". Choose the Discord account again"));
	}

	private String approve(RosterRequest request, Assessment now, boolean create, UUID movedFrom, String account, ManagementPickActor actor) {
		String name = name(request);
		String message = switch (now.state()) {
			case NEW, NEW_SIMILAR -> {
				if (now.state() == State.NEW_SIMILAR && !create) {
					throw new BusinessRuleException(name + ": choose an existing driver or create a new one");
				}
				yield register(request, rosters.createDriver(request.getPsnId(), request.getDisplayName()), null, account);
			}
			case FREE, MOVE, BRING_BACK -> register(request, driver(request), movedFrom, account);
			case DEREGISTER -> {
				remove(request, Removal.DEREGISTER);
				yield name + " left the roster of " + mainTeam(request).getShortName();
			}
			case DEACTIVATE -> {
				remove(request, Removal.DEACTIVATE);
				yield name + " is no longer active";
			}
			case RENAME -> {
				driverService.rename(request.getDriver(), request.getPsnId());
				yield name + " is now " + request.getPsnId();
			}
			case REFUSED, DONE -> throw new BusinessRuleException(now.text());
		};
		settle(request, RosterRequestStatus.APPROVED, actor);
		return message;
	}

	private String register(RosterRequest request, Driver driver, UUID movedFrom, String account) {
		if (account != null) accounts.link(driver, account);
		request.setDriver(driver);
		var team = mainTeam(request);
		return rosters.register(request.getSeason(), driver, team, movedFrom)
				.orElseGet(() -> driver.getPsnId() + " joined the roster of " + team.getShortName());
	}

	private void remove(RosterRequest request, Removal shown) {
		rosters.remove(registrations.findBySeasonIdAndDriverId(request.getSeason().getId(), request.getDriver().getId()).orElseThrow(), shown);
	}

	/** The driver of the request, who may have received the typed PSN ID since it was sent. */
	private Driver driver(RosterRequest request) {
		return request.getDriver() != null ? request.getDriver() : matching.findExactDriver(request.getPsnId()).orElseThrow();
	}

	private RosterRequest settle(RosterRequest request, RosterRequestStatus status, ManagementPickActor actor) {
		request.setStatus(status);
		request.setDecidedBy(actor.userId());
		request.setDecidedAt(clock.instant());
		log.info("Roster request {} is {}", request.getId(), status);
		return request;
	}

	private void announce(List<UUID> decided) {
		if (!decided.isEmpty()) events.publishEvent(new RosterDecided(decided));
	}

	private static Team mainTeam(RosterRequest request) {
		return request.getSeason().activeTeam(request.getTeam()).getParentOrSelf();
	}

	private static String name(RosterRequest request) {
		return request.getDriver() != null ? request.getDriver().getPsnId() : request.getPsnId();
	}
}
