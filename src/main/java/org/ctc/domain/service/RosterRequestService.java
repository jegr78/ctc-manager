package org.ctc.domain.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.RosterRequestStatus;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.PlannedRosterChange;
import org.ctc.domain.picks.RosterActor;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.picks.RosterView;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.RosterRequestRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Stores and withdraws the roster changes a team manager asks for. Management decides them, so no roster changes here. */
@Slf4j
@Service
@RequiredArgsConstructor
public class RosterRequestService {

	public static final int MAX_CHANGES = 20;
	public static final int MAX_OPEN = 50;
	static final String CHANGED = "The roster changed while saving. Try again";
	private static final Duration REJECTIONS_SHOWN = Duration.ofDays(14);
	private static final Comparator<RosterRequest> SENT = Comparator.comparing(RosterRequest::getSubmittedAt)
			.thenComparing(RosterRequest::getPosition);

	private final PickWriteExecutor writes;
	private final PickAccessService access;
	private final DriverTransferService transfers;
	private final RosterAssessor assessor;
	private final DriverOrganisationRule organisations;
	private final DriverMatchingService matching;
	private final RosterRequestRepository requests;
	private final SeasonRepository seasons;
	private final TeamRepository teams;
	private final DriverRepository drivers;
	private final SeasonDriverRepository registrations;
	private final ApplicationEventPublisher events;
	private final Clock clock;

	/** Whom a change is about: a driver, a PSN ID or both. */
	private record Subject(UUID driverId, String psnId) {
		boolean sameDriver(Subject other) { return driverId != null && driverId.equals(other.driverId); }

		boolean overlaps(Subject other) { return sameDriver(other) || psnId != null && psnId.equalsIgnoreCase(other.psnId); }
	}

	/** A driver of a lineup whom management did not want in the roster. */
	public record RejectedAddition(String psnId, Instant decidedAt, String reason) {}

	/** The drivers of the lineup whose latest decided request of the organisation to add or bring them back was rejected. */
	@Transactional(readOnly = true)
	public List<RejectedAddition> rejectedAdditions(Season season, Team team, LineupPayload lineup) {
		var decided = ofOrganisation(requests.findBySeasonId(season.getId()), season, team).stream()
				.filter(request -> request.getKind() == RosterRequestKind.ADD || request.getKind() == RosterRequestKind.BRING_BACK)
				.filter(request -> request.getStatus() != RosterRequestStatus.OPEN && request.getStatus() != RosterRequestStatus.WITHDRAWN)
				.sorted(Comparator.comparing(RosterRequest::getDecidedAt).reversed()).toList();
		var subjects = subjects(decided);
		var rejected = new ArrayList<RejectedAddition>();
		for (var entry : lineup.entries()) {
			var driver = new Subject(entry.driverId(), entry.proposed() ? entry.psnId() : null);
			IntStream.range(0, decided.size()).filter(index -> driver.overlaps(subjects.get(index))).mapToObj(decided::get).findFirst()
					.filter(latest -> latest.getStatus() == RosterRequestStatus.REJECTED)
					.ifPresent(latest -> rejected.add(new RejectedAddition(currentPsnId(entry), latest.getDecidedAt(), latest.getReason())));
		}
		return rejected;
	}

	private String currentPsnId(LineupPayload.Entry entry) {
		return entry.proposed() ? entry.psnId() : drivers.findById(entry.driverId()).map(Driver::getPsnId).orElse(entry.psnId());
	}

	/** The roster and the requests of the organisation. The caller has just authorised the actor, this does not check again. */
	@Transactional(readOnly = true)
	public RosterView view(RosterActor actor) {
		var season = season(actor);
		var team = team(actor.teamId());
		var roster = registrations.findBySeasonId(season.getId()).stream()
				.filter(registration -> organisations.sameEntrant(season, registration.getTeam(), team))
				.sorted(Comparator.comparing(registration -> registration.getDriver().getPsnId(), String.CASE_INSENSITIVE_ORDER)).toList();
		var sent = ofOrganisation(requests.findBySeasonId(season.getId()), season, team).stream().sorted(SENT).toList();
		return new RosterView(team.getShortName(), season.title(),
				roster.stream().filter(SeasonDriver::isInRoster).map(RosterRequestService::choice).toList(),
				roster.stream().filter(registration -> !registration.isInRoster()).map(RosterRequestService::choice).toList(),
				sent.stream().filter(request -> request.getStatus() == RosterRequestStatus.OPEN).map(RosterView.Request::of).toList(),
				rejected(sent).stream().map(RosterView.Request::of).toList());
	}

	/**
	 * Judges the last of the changes as {@link #send} would judge it beside the others, and stores nothing. The caller has just
	 * authorised the actor. Adding a driver who left the roster becomes bringing him back.
	 *
	 * @throws BusinessRuleException with the reason if the change is impossible
	 */
	@Transactional(readOnly = true)
	public PlannedRosterChange plan(RosterActor actor, List<RosterChange> changes) {
		var season = season(actor);
		var wanted = acceptable(changes, open(season, team(actor.teamId())));
		var change = wanted.getLast();
		var assessment = possible(season, team(actor.bindingTeamId()), change);
		if (assessment.state() == State.BRING_BACK) change = new RosterChange(RosterRequestKind.BRING_BACK, change.driverId(), null, null);
		return new PlannedRosterChange(change, name(change), assessment.text());
	}

	/**
	 * Stores all changes of one sending as open requests, or none of them.
	 *
	 * @param batchId identifies the sending, a repeated one returns the stored IDs
	 * @return the IDs of the requests in the order of the changes
	 * @throws BusinessRuleException with the reason of the first change that is impossible
	 */
	public List<UUID> send(RosterActor actor, UUID batchId, List<RosterChange> changes) {
		return writes.executeReadCommitted(() -> {
			var season = admit(actor);
			var stored = requests.findByBatchIdOrderByPosition(batchId);
			if (!stored.isEmpty()) return replay(stored, actor);
			var team = team(actor.teamId());
			var wanted = acceptable(changes, open(season, team));
			var bound = team(actor.bindingTeamId());
			wanted.forEach(change -> possible(season, bound, change));
			var ids = store(season, team, actor, batchId, wanted);
			events.publishEvent(new RosterRequestsReceived(batchId));
			log.info("Stored {} roster requests of team {} in season {}, batch {}", ids.size(), team.getId(), season.getId(), batchId);
			return ids;
		}, CHANGED);
	}

	/** Withdraws the open ones among the requests, if they belong to the actor's organisation, and returns their number. */
	public int withdraw(RosterActor actor, Set<UUID> requestIds) {
		return writes.executeReadCommitted(() -> {
			var season = admit(actor);
			var withdrawn = open(season, team(actor.teamId())).stream().filter(request -> requestIds.contains(request.getId())).toList();
			for (var request : withdrawn) {
				request.setStatus(RosterRequestStatus.WITHDRAWN);
				request.setDecidedBy(actor.userId());
				request.setDecidedAt(clock.instant());
				log.info("Withdrew roster request {}", request.getId());
			}
			return withdrawn.size();
		}, CHANGED);
	}

	/** Locks the season, so that no other sending, decision or deletion runs beside this one, and checks the actor again. */
	private Season admit(RosterActor actor) {
		var season = transfers.lockSeason(actor.seasonId(), CHANGED);
		access.recheckRoster(actor);
		return season;
	}

	private static List<UUID> replay(List<RosterRequest> stored, RosterActor actor) {
		var first = stored.getFirst();
		if (!first.getTeam().getId().equals(actor.teamId()) || !first.getSeason().getId().equals(actor.seasonId())) {
			throw new BusinessRuleException("This request belongs to another team");
		}
		return stored.stream().map(RosterRequest::getId).toList();
	}

	/** The changes in the form they are stored, if limits and PSN IDs are kept and no two requests are about the same driver. */
	private List<RosterChange> acceptable(List<RosterChange> changes, List<RosterRequest> open) {
		requireWithinLimits(changes.size(), open.size());
		var wanted = canonical(changes);
		requireUnique(wanted, open);
		return wanted;
	}

	private RosterAssessor.Assessment possible(Season season, Team bound, RosterChange change) {
		var assessment = assessor.assessForTeam(season, bound, change);
		if (assessment.state() == State.REFUSED || assessment.state() == State.DONE) throw new BusinessRuleException(assessment.text());
		return assessment;
	}

	private String name(RosterChange change) {
		return isNewDriver(change) ? LineupPayload.Entry.proposal(change.psnId(), change.displayName()).label()
				: drivers.findById(change.driverId()).orElseThrow(() -> new EntityNotFoundException("Driver", change.driverId())).getPsnId();
	}

	private static void requireWithinLimits(int changes, int open) {
		if (changes < 1 || changes > MAX_CHANGES) throw new BusinessRuleException("Send 1 to " + MAX_CHANGES + " changes at a time");
		if (open + changes > MAX_OPEN) {
			throw new BusinessRuleException("Your team can have at most " + MAX_OPEN + " open requests. Withdraw some or wait for management");
		}
	}

	private void requireUnique(List<RosterChange> changes, List<RosterRequest> open) {
		var waiting = subjects(open);
		var earlier = new ArrayList<Subject>();
		for (var change : changes) {
			var subject = new Subject(change.driverId(), change.psnId());
			waiting.stream().filter(subject::overlaps).findFirst().ifPresent(other -> {
				throw new BusinessRuleException("There is already an open request for " + common(subject, other) + ". Withdraw it first");
			});
			earlier.stream().filter(subject::overlaps).findFirst().ifPresent(other -> {
				throw new BusinessRuleException(common(subject, other) + " is already in your changes");
			});
			earlier.add(subject);
		}
	}

	/** The PSN ID that tells the team what two subjects share. */
	private String common(Subject subject, Subject other) {
		return subject.sameDriver(other) ? drivers.findById(subject.driverId()).map(Driver::getPsnId).orElse("this driver") : subject.psnId();
	}

	/** Checks the PSN IDs, drops values the kind does not use and turns a new driver with a known PSN ID into that driver. */
	private List<RosterChange> canonical(List<RosterChange> changes) {
		var valid = changes.stream().map(RosterRequestService::valid).toList();
		var known = matching.findExactDrivers(valid.stream().filter(RosterRequestService::isNewDriver).map(RosterChange::psnId).toList());
		return valid.stream().map(change -> isNewDriver(change) && known.containsKey(change.psnId())
				? new RosterChange(change.kind(), known.get(change.psnId()).getId(), null, null) : change).toList();
	}

	private static RosterChange valid(RosterChange change) {
		boolean newDriver = isNewDriver(change);
		if (!newDriver && change.kind() != RosterRequestKind.RENAME) return new RosterChange(change.kind(), change.driverId(), null, null);
		try {
			var entry = LineupPayload.Entry.proposal(change.psnId(), newDriver ? change.displayName() : null);
			return new RosterChange(change.kind(), change.driverId(), entry.psnId(), entry.displayName());
		} catch (IllegalArgumentException invalid) {
			throw new BusinessRuleException(newDriver ? invalid.getMessage()
					: "The new PSN ID has 3 to 16 letters, digits, hyphens or underscores and starts with a letter");
		}
	}

	private static boolean isNewDriver(RosterChange change) {
		return change.kind() == RosterRequestKind.ADD && change.driverId() == null;
	}

	private List<UUID> store(Season season, Team team, RosterActor actor, UUID batchId, List<RosterChange> changes) {
		var now = clock.instant();
		var rows = new ArrayList<RosterRequest>();
		for (var change : changes) {
			var request = new RosterRequest();
			request.setSeason(season);
			request.setTeam(team);
			request.setKind(change.kind());
			if (change.driverId() != null) request.setDriver(drivers.getReferenceById(change.driverId()));
			request.setPsnId(change.psnId());
			request.setDisplayName(change.displayName());
			request.setBatchId(batchId);
			request.setPosition(rows.size());
			request.setChannelId(actor.channelId());
			request.setSubmittedBy(actor.userId());
			request.setSubmittedAt(now);
			rows.add(request);
		}
		return requests.saveAll(rows).stream().map(RosterRequest::getId).toList();
	}

	/** The latest rejections whose driver or PSN ID the team has not asked for again, newest first. */
	private List<RosterRequest> rejected(List<RosterRequest> sent) {
		var since = clock.instant().minus(REJECTIONS_SHOWN);
		var subjects = subjects(sent);
		var rejected = new ArrayList<RosterRequest>();
		for (int index = 0; index < sent.size(); index++) {
			var request = sent.get(index);
			var subject = subjects.get(index);
			if (request.getStatus() == RosterRequestStatus.REJECTED && !request.getDecidedAt().isBefore(since)
					&& subjects.subList(index + 1, subjects.size()).stream().noneMatch(subject::overlaps)) rejected.add(request);
		}
		rejected.sort(Comparator.comparing(RosterRequest::getDecidedAt).reversed());
		return rejected;
	}

	/** The subject of each request, a new driver counting as the one who has his PSN ID by now. */
	private List<Subject> subjects(List<RosterRequest> stored) {
		var changes = stored.stream().map(RosterChange::of).toList();
		var known = matching.findExactDrivers(changes.stream().filter(RosterRequestService::isNewDriver).map(RosterChange::psnId).toList());
		return changes.stream().map(change -> new Subject(isNewDriver(change) && known.containsKey(change.psnId())
				? known.get(change.psnId()).getId() : change.driverId(), change.psnId())).toList();
	}

	private List<RosterRequest> open(Season season, Team team) {
		return ofOrganisation(requests.findBySeasonIdAndStatus(season.getId(), RosterRequestStatus.OPEN), season, team);
	}

	private List<RosterRequest> ofOrganisation(List<RosterRequest> stored, Season season, Team team) {
		return stored.stream().filter(request -> organisations.sameEntrant(season, request.getTeam(), team)).toList();
	}

	private Season season(RosterActor actor) {
		return seasons.findById(actor.seasonId()).orElseThrow(() -> new EntityNotFoundException("Season", actor.seasonId()));
	}

	private Team team(UUID teamId) {
		return teams.findById(teamId).orElseThrow(() -> new EntityNotFoundException("Team", teamId));
	}

	private static LineupChoice choice(SeasonDriver registration) {
		return LineupChoice.known(registration.getDriver(), registration.getTeam().getShortName());
	}
}
