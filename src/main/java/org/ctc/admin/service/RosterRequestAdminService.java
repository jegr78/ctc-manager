package org.ctc.admin.service;

import jakarta.persistence.criteria.Predicate;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RosterDecisionForm;
import org.ctc.admin.dto.RosterRequestFilter;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.discord.service.AccountSuggestions;
import org.ctc.discord.service.AccountSuggestions.Wanted;
import org.ctc.discord.service.GuildMemberDirectory;
import org.ctc.discord.service.GuildMemberNames;
import org.ctc.discord.service.TeamRoleService;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

/** Prepares the page of the roster requests and forwards its decisions. */
@Service
@RequiredArgsConstructor
public class RosterRequestAdminService {

	private static final int DECIDED_PER_PAGE = 10;
	private static final Sort NEWEST_DECISION = Sort.by(Sort.Direction.DESC, "decidedAt", "id");
	private static final List<StatusChoice> STATUSES = List.of(new StatusChoice(RosterRequestStatus.APPROVED, "Approved"),
			new StatusChoice(RosterRequestStatus.REJECTED, "Rejected"), new StatusChoice(RosterRequestStatus.WITHDRAWN, "Withdrawn"),
			new StatusChoice(RosterRequestStatus.CLOSED, "Closed"));

	private static final Set<RosterRequestStatus> DONE = EnumSet.of(RosterRequestStatus.APPROVED, RosterRequestStatus.CLOSED);

	private static final Set<State> JOINING = EnumSet.of(State.FREE, State.NEW, State.NEW_SIMILAR, State.MOVE, State.BRING_BACK);
	private static final Set<State> LEAVING = EnumSet.of(State.DEREGISTER, State.DEACTIVATE);

	private final RosterRequestRepository requests;
	private final DriverRepository drivers;
	private final RosterAssessor assessor;
	private final RosterDecisionService decisions;
	private final PickSessionEpoch epoch;
	private final ManagerIdentity managers;
	private final GuildMemberNames memberNames;
	private final GuildMemberDirectory directory;
	private final AccountSuggestions suggestions;
	private final DriverMatchingService matching;

	/**
	 * What the page shows.
	 *
	 * @param filter   the filter with the page of the decided requests that is really shown
	 * @param teams    the teams the decided requests can be filtered by
	 * @param statuses the statuses the decided requests can be filtered by
	 */
	public record Overview(RosterRequestFilter filter, String generation, List<Group> groups, Page<Decided> decided, List<TeamChoice> teams,
	                       List<StatusChoice> statuses) {
		public int openCount() { return groups.stream().mapToInt(group -> group.items().size()).sum(); }

		public boolean selectable() { return groups.stream().flatMap(group -> group.items().stream()).anyMatch(Item::collective); }

		public boolean shows(UUID requestId) {
			return groups.stream().flatMap(group -> group.items().stream()).anyMatch(item -> item.id().equals(requestId));
		}

		/** The address of the previous page of the decided requests. */
		public String previousPage() { return address(filter.pageNumber() - 1); }

		public String nextPage() { return address(filter.pageNumber() + 1); }

		private String address(int page) {
			var address = UriComponentsBuilder.fromPath("/admin/roster-requests").fragment("decided-requests");
			filter.withPage(page).parameters().forEach(address::queryParam);
			return address.toUriString();
		}
	}

	/** The open requests of one team in one season. */
	public record Group(String title, List<Item> items) {}

	public record TeamChoice(UUID id, String label) {}

	public record StatusChoice(RosterRequestStatus value, String label) {}

	public record DriverChoice(String value, String label) {}

	/**
	 * An open request with what an approval would do now.
	 *
	 * @param sentBy  the Discord ID of the team manager
	 * @param similar the drivers a new one could be
	 * @param others  all other drivers, empty unless the request asks for a new one
	 * @param form    the values of the fields
	 * @param refusal why the submitted form was refused, or null
	 * @param account the linked Discord account of the driver, or null
	 * @param wanted  for a driver who joins without an account, the names to look for on Discord, none if he is marked as
	 *                not on Discord, otherwise null
	 * @param loses   the main team whose Discord role a removal takes now, or null
	 */
	public record Item(UUID id, String title, String displayName, Instant sentAt, String sentBy, Assessment now, List<DriverChoice> similar,
	                   List<DriverChoice> others, RosterDecisionForm form, String refusal,
	                   String account, Wanted wanted, String loses) {
		public boolean collective() { return now.collective(); }

		/** The value of the checkbox, one field for each request. */
		public String shown() { return id + "|" + now.token(); }

		public boolean newDriver() { return now.state() == State.NEW || choiceRequired(); }

		public boolean choiceRequired() { return now.state() == State.NEW_SIMILAR; }

		public boolean accountField() { return wanted != null; }

		public boolean move() { return now.state() == State.MOVE; }

		public boolean done() { return now.state() == State.DONE; }

		public boolean approvable() { return !done() && now.state() != State.REFUSED; }
	}

	/** {@code withdrawnBy} is the Discord ID of the team manager, then {@code decidedBy} is null. */
	public record Decided(String title, String team, String season, String status, String decidedBy, String withdrawnBy, Instant decidedAt, String reason) {}

	/** What the field for the Discord account of one request holds and the hint below it, null for the usual one. */
	public record AccountField(String value, String hint) {}

	/** The names of team managers and linked drivers on Discord. */
	public record Managers(Map<String, String> names) {
		public Managers { names = Map.copyOf(names); }

		public String name(String discordId) { return names.getOrDefault(discordId, "team member " + discordId); }

		public String account(String discordId) { return names.getOrDefault(discordId, discordId); }
	}

	/** The fields for the Discord accounts by request. Outside the transaction of the page, because it may ask Discord. */
	public Map<UUID, AccountField> accountFields(Overview page) {
		var items = page.groups().stream().flatMap(group -> group.items().stream()).filter(Item::accountField).toList();
		if (items.isEmpty()) return Map.of();
		var listing = directory.load();
		var suggested = suggestions.suggest(items.stream().collect(Collectors.toMap(Item::id, Item::wanted)), listing.members(), drivers.findLinkedDiscordUserIds());
		return items.stream().collect(Collectors.toMap(Item::id, item -> {
			if (item.refusal() != null) return new AccountField(item.form().getDiscordUserId(), null);
			if (item.wanted().names().isEmpty()) return new AccountField("", "Marked as not on Discord");
			var member = suggested.get(item.id());
			return member == null ? new AccountField("", listing.problem()) : new AccountField(member.userId(), AccountSuggestions.hint(member, item.wanted().roleIds()));
		}));
	}

	/** The team managers and linked drivers of the page. Outside the transaction of the page, because it may ask Discord. */
	public Managers managers(Overview page) {
		return new Managers(memberNames.of(Stream.concat(page.groups().stream().flatMap(group -> group.items().stream())
						.flatMap(item -> Stream.of(item.sentBy(), item.account())).filter(Objects::nonNull),
				page.decided().stream().map(Decided::withdrawnBy).filter(Objects::nonNull)).toList()));
	}

	public long openCount() { return requests.countByStatus(RosterRequestStatus.OPEN); }

	@Transactional(readOnly = true)
	public Overview overview(RosterRequestFilter filter) { return overview(filter, null, null, null); }

	/** The page after a refusal, with the submitted values of that request. */
	@Transactional(readOnly = true)
	public Overview overview(RosterRequestFilter filter, UUID refusedId, RosterDecisionForm submitted, String refusal) {
		var seasonId = filter.seasonId();
		var open = seasonId == null ? requests.findByStatusOrderBySubmittedAtAscPositionAsc(RosterRequestStatus.OPEN)
				: requests.findBySeasonIdAndStatusOrderBySubmittedAtAscPositionAsc(seasonId, RosterRequestStatus.OPEN);
		var assessments = assessor.assessAll(open);
		boolean choices = assessments.values().stream().anyMatch(now -> now.state() == State.NEW || now.state() == State.NEW_SIMILAR);
		var known = choices ? drivers.findAll().stream().sorted(Comparator.comparing(Driver::getPsnId, String.CASE_INSENSITIVE_ORDER))
				.map(RosterRequestAdminService::choice).toList() : List.<DriverChoice>of();
		var groups = open.stream().collect(Collectors.groupingBy(
				request -> List.of(request.getSeason().getId(), request.getTeam().getId()), LinkedHashMap::new, Collectors.toList())).values();
		var decided = decided(filter);
		var teams = requests.findTeamsWithDecidedRequests().stream().map(team -> new TeamChoice(team.getId(), team.getShortName()))
				.sorted(Comparator.comparing(TeamChoice::label, String.CASE_INSENSITIVE_ORDER)).toList();
		return new Overview(filter.withPage(decided.getNumber()), epoch.managementGeneration(), groups.stream().map(group -> new Group(group(group.getFirst(), seasonId == null),
				group.stream().map(request -> {
					boolean refused = request.getId().equals(refusedId);
					return item(request, assessments.get(request.getId()), known, refused ? submitted : new RosterDecisionForm(), refused ? refusal : null);
				}).toList())).toList(), decided.map(RosterRequestAdminService::decided), teams, STATUSES);
	}

	/** The asked page of the decided requests, or the last one if there are fewer. */
	private Page<RosterRequest> decided(RosterRequestFilter filter) {
		var found = requests.findAll(matching(filter), PageRequest.of(filter.pageNumber(), DECIDED_PER_PAGE, NEWEST_DECISION));
		return found.hasContent() || found.getTotalPages() == 0 ? found
				: requests.findAll(matching(filter), PageRequest.of(found.getTotalPages() - 1, DECIDED_PER_PAGE, NEWEST_DECISION));
	}

	private static Specification<RosterRequest> matching(RosterRequestFilter filter) {
		return (request, query, builder) -> {
			var conditions = new ArrayList<Predicate>();
			conditions.add(builder.notEqual(request.get("status"), RosterRequestStatus.OPEN));
			if (filter.seasonId() != null) conditions.add(builder.equal(request.get("season").get("id"), filter.seasonId()));
			if (filter.status() != null) conditions.add(builder.equal(request.get("status"), filter.status()));
			if (filter.teamId() != null) conditions.add(builder.equal(request.get("team").get("id"), filter.teamId()));
			return builder.and(conditions.toArray(Predicate[]::new));
		};
	}

	/** Approves the ticked requests, each sent as {@link Item#shown()}. */
	public Outcome approveSelected(List<String> selected, String generation, Principal principal) {
		if (selected.isEmpty()) throw new BusinessRuleException("Select at least one request");
		return decisions.approveAll(selected.stream().map(RosterRequestAdminService::shown).toList(), actor(principal, generation));
	}

	public Approval approve(UUID requestId, RosterDecisionForm form, Principal principal) {
		boolean create = RosterDecisionForm.CREATE.equals(form.getChoice());
		return decisions.approve(new Shown(requestId, form.getToken()), create ? null : link(form.getChoice()), create, form.getMovedFrom(),
				form.getDiscordUserId(), actor(principal, form.getGeneration()));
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

	private Item item(RosterRequest request, Assessment now, List<DriverChoice> known, RosterDecisionForm form, String refusal) {
		if (!now.token().equals(form.getToken())) form.setChoice("");
		var similar = now.similar().stream().map(hit -> new DriverChoice(hit.driverId().toString(), hit.label())).toList();
		boolean unknown = now.state() == State.NEW || now.state() == State.NEW_SIMILAR;
		var driver = unknown || request.getDriver() != null || request.getPsnId() == null ? request.getDriver()
				: matching.findExactDriver(request.getPsnId()).orElse(null);
		String account = driver == null ? null : driver.getDiscordUserId();
		boolean joins = JOINING.contains(now.state());
		var roleIds = joins ? TeamRoleService.roleIds(request.getSeason(), request.getTeam()) : Set.<String>of();
		var wanted = !joins || account != null ? null : driver == null ? new Wanted(names(request), roleIds)
				: driver.isNotOnDiscord() ? new Wanted(Set.of(), roleIds) : Wanted.of(driver, roleIds);
		boolean loses = LEAVING.contains(now.state()) && request.getSeason().isActive();
		var listed = similar.stream().map(DriverChoice::value).collect(Collectors.toSet());
		return new Item(request.getId(), title(request), request.getDisplayName(), request.getSubmittedAt(), request.getSubmittedBy(), now, similar,
				unknown ? known.stream().filter(choice -> !listed.contains(choice.value())).toList() : List.of(),
				form, refusal, joins || loses ? account : null, wanted, loses ? request.getTeam().getShortName() : null);
	}

	private static Set<String> names(RosterRequest request) {
		return Stream.of(request.getPsnId(), request.getDisplayName()).filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
	}

	private static Decided decided(RosterRequest request) {
		String status = STATUSES.stream().filter(choice -> choice.value() == request.getStatus()).findFirst().orElseThrow().label();
		boolean withdrawn = request.getStatus() == RosterRequestStatus.WITHDRAWN;
		return new Decided(title(request), request.getTeam().getShortName(), request.getSeason().getDisplayLabel(), status,
				withdrawn ? null : request.getDecidedBy(), withdrawn ? request.getDecidedBy() : null, request.getDecidedAt(), request.getReason());
	}

	private static String group(RosterRequest request, boolean withSeason) {
		return request.getTeam().getShortName() + (withSeason ? " · " + request.getSeason().getDisplayLabel() : "");
	}

	private static DriverChoice choice(Driver driver) {
		boolean named = driver.getNickname() != null && !driver.getNickname().equals(driver.getPsnId());
		return new DriverChoice(driver.getId().toString(), driver.getPsnId() + (named ? " (" + driver.getNickname() + ")" : ""));
	}

	/** The change in words. A renamed driver has the new PSN ID or a later one, and a linked one another than the team sent. */
	private static String title(RosterRequest request) {
		String driver = request.getDriver() == null ? request.getPsnId() : request.getDriver().getPsnId();
		boolean other = request.getPsnId() != null && !request.getPsnId().equals(driver);
		return switch (request.getKind()) {
			case ADD -> "Add " + driver + (other ? " (sent as " + request.getPsnId() + ")" : "");
			case REMOVE -> "Remove " + driver;
			case RENAME -> (other && !DONE.contains(request.getStatus()) ? "Rename " + driver : "Rename") + " to " + request.getPsnId();
			case BRING_BACK -> "Bring back " + driver;
		};
	}
}
