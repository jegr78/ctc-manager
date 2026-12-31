package org.ctc.admin.service;

import java.security.Principal;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RosterDecisionForm;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.service.PickSessionEpoch;
import org.ctc.domain.service.RosterAssessor;
import org.ctc.domain.service.RosterAssessor.Assessment;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.ctc.domain.service.RosterDecisionService;
import org.ctc.domain.service.RosterDecisionService.Approval;
import org.ctc.domain.service.RosterDecisionService.Outcome;
import org.ctc.domain.service.RosterDecisionService.Shown;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the page of the roster requests and forwards its decisions. */
@Service
@RequiredArgsConstructor
public class RosterRequestAdminService {

	private final RosterRequestRepository requests;
	private final DriverRepository drivers;
	private final RosterAssessor assessor;
	private final RosterDecisionService decisions;
	private final PickSessionEpoch epoch;
	private final ManagerIdentity managers;

	public record Page(UUID seasonId, String generation, List<Group> groups, List<Decided> decided) {
		public int openCount() { return groups.stream().mapToInt(group -> group.items().size()).sum(); }

		public boolean selectable() { return groups.stream().flatMap(group -> group.items().stream()).anyMatch(Item::collective); }

		public boolean shows(UUID requestId) {
			return groups.stream().flatMap(group -> group.items().stream()).anyMatch(item -> item.id().equals(requestId));
		}
	}

	/** The open requests of one team in one season. */
	public record Group(String title, List<Item> items) {}

	public record DriverChoice(String value, String label) {}

	/**
	 * An open request with what an approval would do now.
	 *
	 * @param similar the drivers a new one could be
	 * @param others  all other drivers, empty unless the request asks for a new one
	 * @param form    the values of the fields
	 * @param refusal why the submitted form was refused, or null
	 */
	public record Item(UUID id, String title, String displayName, Instant sentAt, Assessment now, List<DriverChoice> similar,
	                   List<DriverChoice> others, RosterDecisionForm form, String refusal) {
		public boolean collective() { return now.collective(); }

		/** The value of the checkbox, one field for each request. */
		public String shown() { return id + "|" + now.token(); }

		public boolean newDriver() { return now.state() == State.NEW || choiceRequired(); }

		public boolean choiceRequired() { return now.state() == State.NEW_SIMILAR; }

		public boolean move() { return now.state() == State.MOVE; }

		public boolean done() { return now.state() == State.DONE; }

		public boolean approvable() { return !done() && now.state() != State.REFUSED; }
	}

	public record Decided(String title, String team, String season, String status, String decidedBy, Instant decidedAt, String reason) {}

	public long openCount() { return requests.countByStatus(RosterRequestStatus.OPEN); }

	/** The requests of one season, or of all seasons for null. */
	@Transactional(readOnly = true)
	public Page page(UUID seasonId) { return page(seasonId, null, null, null); }

	/** The page after a refusal, with the submitted values of that request. */
	@Transactional(readOnly = true)
	public Page page(UUID seasonId, UUID refusedId, RosterDecisionForm submitted, String refusal) {
		var all = seasonId == null ? requests.findAllByOrderBySubmittedAtAscPositionAsc()
				: requests.findBySeasonIdOrderBySubmittedAtAscPositionAsc(seasonId);
		var open = all.stream().filter(request -> request.getStatus() == RosterRequestStatus.OPEN).toList();
		var assessments = assessor.assessAll(open);
		boolean choices = assessments.values().stream().anyMatch(now -> now.state() == State.NEW || now.state() == State.NEW_SIMILAR);
		var known = choices ? drivers.findAll().stream().sorted(Comparator.comparing(Driver::getPsnId, String.CASE_INSENSITIVE_ORDER))
				.map(RosterRequestAdminService::choice).toList() : List.<DriverChoice>of();
		var groups = open.stream().collect(Collectors.groupingBy(
				request -> List.of(request.getSeason().getId(), request.getTeam().getId()), LinkedHashMap::new, Collectors.toList())).values();
		return new Page(seasonId, epoch.managementGeneration(), groups.stream().map(group -> new Group(group(group.getFirst(), seasonId == null),
				group.stream().map(request -> {
					boolean refused = request.getId().equals(refusedId);
					return item(request, assessments.get(request.getId()), known, refused ? submitted : new RosterDecisionForm(), refused ? refusal : null);
				}).toList())).toList(),
				all.stream().filter(request -> request.getStatus() != RosterRequestStatus.OPEN)
						.sorted(Comparator.comparing(RosterRequest::getDecidedAt).reversed()).map(RosterRequestAdminService::decided).toList());
	}

	/** Approves the ticked requests, each sent as {@link Item#shown()}. */
	public Outcome approveSelected(List<String> selected, String generation, Principal principal) {
		if (selected.isEmpty()) throw new BusinessRuleException("Select at least one request");
		return decisions.approveAll(selected.stream().map(RosterRequestAdminService::shown).toList(), actor(principal, generation));
	}

	public Approval approve(UUID requestId, RosterDecisionForm form, Principal principal) {
		boolean create = RosterDecisionForm.CREATE.equals(form.getChoice());
		return decisions.approve(new Shown(requestId, form.getToken()), create ? null : link(form.getChoice()), create, form.getMovedFrom(),
				actor(principal, form.getGeneration()));
	}

	public String reject(UUID requestId, RosterDecisionForm form, Principal principal) {
		decisions.reject(new Shown(requestId, form.getToken()), form.getReason(), actor(principal, form.getGeneration()));
		return "Roster request rejected";
	}

	public String close(UUID requestId, RosterDecisionForm form, Principal principal) {
		decisions.close(requestId, actor(principal, form.getGeneration()));
		return "Roster request closed";
	}

	private ManagementPickActor actor(Principal principal, String generation) {
		return new ManagementPickActor(managers.of(principal), generation);
	}

	private static Shown shown(String selected) {
		int separator = selected.indexOf('|');
		try {
			return new Shown(UUID.fromString(selected.substring(0, Math.max(separator, 0))), selected.substring(separator + 1));
		} catch (IllegalArgumentException unreadable) {
			throw new BusinessRuleException("Reload the page and select the requests again");
		}
	}

	private static UUID link(String choice) {
		if (choice == null || choice.isBlank()) return null;
		try {
			return UUID.fromString(choice);
		} catch (IllegalArgumentException unreadable) {
			throw new BusinessRuleException("Choose an existing driver or create a new one");
		}
	}

	private static Item item(RosterRequest request, Assessment now, List<DriverChoice> known, RosterDecisionForm form, String refusal) {
		if (!now.token().equals(form.getToken())) form.setChoice("");
		var similar = now.similar().stream().map(hit -> new DriverChoice(hit.driverId().toString(), hit.label())).toList();
		var listed = similar.stream().map(DriverChoice::value).collect(Collectors.toSet());
		return new Item(request.getId(), title(request), request.getDisplayName(), request.getSubmittedAt(), now, similar,
				now.state() == State.NEW || now.state() == State.NEW_SIMILAR ? known.stream().filter(driver -> !listed.contains(driver.value())).toList() : List.of(),
				form, refusal);
	}

	private static Decided decided(RosterRequest request) {
		String status = switch (request.getStatus()) {
			case OPEN -> "Open";
			case APPROVED -> "Approved";
			case REJECTED -> "Rejected";
			case WITHDRAWN -> "Withdrawn";
			case CLOSED -> "Closed";
		};
		boolean byTeam = request.getStatus() == RosterRequestStatus.WITHDRAWN;
		return new Decided(title(request), request.getTeam().getShortName(), request.getSeason().getDisplayLabel(), status,
				(byTeam ? "Team member " : "") + request.getDecidedBy(), request.getDecidedAt(), request.getReason());
	}

	private static String group(RosterRequest request, boolean withSeason) {
		return request.getTeam().getShortName() + (withSeason ? " · " + request.getSeason().getDisplayLabel() : "");
	}

	private static DriverChoice choice(Driver driver) {
		boolean named = driver.getNickname() != null && !driver.getNickname().equals(driver.getPsnId());
		return new DriverChoice(driver.getId().toString(), driver.getPsnId() + (named ? " (" + driver.getNickname() + ")" : ""));
	}

	/** The change in words. A renamed driver already has the new PSN ID, and a linked one another than the team sent. */
	private static String title(RosterRequest request) {
		String driver = request.getDriver() == null ? request.getPsnId() : request.getDriver().getPsnId();
		boolean other = request.getPsnId() != null && !request.getPsnId().equals(driver);
		return switch (request.getKind()) {
			case ADD -> "Add " + driver + (other ? " (sent as " + request.getPsnId() + ")" : "");
			case REMOVE -> "Remove " + driver;
			case RENAME -> other ? "Rename " + driver + " to " + request.getPsnId() : "Rename to " + driver;
			case BRING_BACK -> "Bring back " + driver;
		};
	}
}
