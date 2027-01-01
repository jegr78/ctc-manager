package org.ctc.domain.service;

import static org.ctc.util.LogSanitizer.sanitize;

import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriverMergeService {
    private final ScoreWriteLockService scoreLocks;
    private final RaceDisqualificationRevisionRepository disqualifications;
    private final RacePenaltyLifecycleGuard penaltyGuard;

	private final DriverRepository driverRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final RaceResultRepository raceResultRepository;
	private final PsnAliasRepository psnAliasRepository;
	private final ScoringService scoringService;
	private final RosterRequestRepository rosterRequests;
	private final DriverAccountService accounts;
	private final DriverTransferService transfers;
	private final DriverOrganisationRule organisations;
	private final ApplicationEventPublisher events;

	@Transactional(readOnly = true)
	public MergePreview previewMerge(UUID sourceId, UUID targetId) {
		// Self-merge prevention (same as merge())
		if (sourceId.equals(targetId)) {
			throw new BusinessRuleException("Cannot merge driver with itself");
		}

		// Entity existence validation (same as merge())
		var source = driverRepository.findById(sourceId)
				.orElseThrow(() -> new EntityNotFoundException("Driver", sourceId));
		var target = driverRepository.findById(targetId)
				.orElseThrow(() -> new EntityNotFoundException("Driver", targetId));
		DriverAccountService.requireOneAccount(source, target);

		// Count SeasonDriver reassign vs duplicate (read-only, no save/delete)
		int sdReassign = 0;
		int sdDuplicate = 0;
		for (var sd : seasonDriverRepository.findByDriverId(sourceId)) {
			if (seasonDriverRepository.findBySeasonIdAndDriverId(sd.getSeason().getId(), targetId).isPresent()) {
				sdDuplicate++;
			} else {
				sdReassign++;
			}
		}

		// Count RaceLineup reassign vs duplicate (read-only, no save/delete)
		int rlReassign = 0;
		int rlDuplicate = 0;
		for (var rl : raceLineupRepository.findByDriverId(sourceId)) {
			if (raceLineupRepository.findByRaceIdAndDriverId(rl.getRace().getId(), targetId).isPresent()) {
				rlDuplicate++;
			} else {
				rlReassign++;
			}
		}

		// Count RaceResult reassign vs duplicate (read-only, no save/delete)
		int rrReassign = 0;
		int rrDuplicate = 0;
		for (var rr : raceResultRepository.findByDriverId(sourceId)) {
			if (raceResultRepository.findByRaceIdAndDriverId(rr.getRace().getId(), targetId).isPresent()) {
				rrDuplicate++;
			} else {
				rrReassign++;
			}
		}

		// Count PsnAlias entries to reassign (read-only)
		int aliasCount = psnAliasRepository.findByDriverId(sourceId).size();

		return new MergePreview(sdReassign, sdDuplicate, rlReassign, rlDuplicate, rrReassign, rrDuplicate, aliasCount);
	}

	/** Runs READ_COMMITTED, so that the checks see results saved while it waited for the season locks. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public MergeResult merge(UUID sourceId, UUID targetId) {
        scoreLocks.lockAllSeasons();
        var raceResults = raceResultRepository.findByDriverId(sourceId);
        if (!disqualifications.findDriverHistoryForUpdate(sourceId).isEmpty()
                || raceResults.stream().anyMatch(org.ctc.domain.model.RaceResult::isDisqualified))
            throw new BusinessRuleException("Cannot merge a source driver with DSQ state or permanent DSQ history");
        if (raceResults.stream().anyMatch(result -> penaltyGuard.protects(result.getRace())))
            throw new BusinessRuleException("Cannot merge a source driver whose results carry team penalty history; correct the driver in the result editor");
		if (sourceId.equals(targetId)) {
			throw new BusinessRuleException("Cannot merge driver with itself");
		}

		var source = driverRepository.findById(sourceId)
				.orElseThrow(() -> new EntityNotFoundException("Driver", sourceId));
		var target = driverRepository.findById(targetId)
				.orElseThrow(() -> new EntityNotFoundException("Driver", targetId));

		accounts.lockForMerge(source, target);
		var targetResults = raceResultRepository.findByDriverId(targetId);
		var racesScoredByTarget = targetResults.stream().map(result -> result.getRace().getId()).collect(Collectors.toSet());
		keepResultTeams(source, target, raceResults, targetResults, racesScoredByTarget);

		// Reassign SeasonDriver entries, dropping duplicates.
		var seasonDrivers = seasonDriverRepository.findByDriverId(sourceId);
		int seasonDriversReassigned = 0;
		int seasonDriversDropped = 0;
		for (var sd : seasonDrivers) {
			var conflict = seasonDriverRepository.findBySeasonIdAndDriverId(
					sd.getSeason().getId(), targetId);
			if (conflict.isPresent()) {
				if (sd.isInRoster()) conflict.get().setInRoster(true);
				boolean left = !organisations.sameEntrant(sd.getSeason(), sd.getTeam(), conflict.get().getTeam());
				events.publishEvent(new RosterMoved(sd.getSeason().getId(), targetId, left ? sd.getTeam().getId() : null));
				log.info("Dropping duplicate SeasonDriver for season '{}' during merge of driver [{}] into [{}]",
						sanitize(sd.getSeason().getName()), sourceId, targetId);
				sd.getSeason().getSeasonDrivers().remove(sd);
                source.getSeasonDrivers().remove(sd);
				seasonDriverRepository.delete(sd);
				seasonDriversDropped++;
			} else {
				sd.setDriver(target);
				seasonDriverRepository.save(sd);
				events.publishEvent(new RosterMoved(sd.getSeason().getId(), targetId, null));
				seasonDriversReassigned++;
			}
		}

		// Reassign RaceLineup entries, dropping duplicates.
		var raceLineups = raceLineupRepository.findByDriverId(sourceId);
		int raceLineupsReassigned = 0;
		int raceLineupsDropped = 0;
		Map<UUID, Race> affectedRaces = new LinkedHashMap<>();
		Set<UUID> racesWithDroppedResults = new HashSet<>();
		for (var rl : raceLineups) {
			affectedRaces.putIfAbsent(rl.getRace().getId(), rl.getRace());
			var conflict = raceLineupRepository.findByRaceIdAndDriverId(
					rl.getRace().getId(), targetId);
			boolean targetScored = racesScoredByTarget.contains(rl.getRace().getId());
			boolean sourceScored = raceResults.stream().anyMatch(rr -> rr.getRace().getId().equals(rl.getRace().getId()));
			if (conflict.isPresent() && sourceScored && !targetScored) {
				conflict.get().setTeam(rl.getTeam());
				conflict.get().setGuest(rl.isGuest());
				if (rl.getPsnId() != null) conflict.get().setPsnId(rl.getPsnId());
				raceLineupRepository.save(conflict.get());
			} else if (conflict.isPresent() && !targetScored && conflict.get().getPsnId() == null) {
				conflict.get().setPsnId(rl.getPsnId());
				raceLineupRepository.save(conflict.get());
			}
			if (conflict.isPresent() || targetScored && (rl.isGuest() || !sameTeam(rl.getTeam(), attributedTeam(rl.getRace(), targetId)))) {
				log.info("Dropping duplicate RaceLineup for race [{}] during merge of driver [{}] into [{}]",
						rl.getRace().getId(), sourceId, targetId);
				raceLineupRepository.delete(rl);
				raceLineupsDropped++;
			} else {
				rl.setDriver(target);
				raceLineupRepository.save(rl);
				raceLineupsReassigned++;
			}
		}

		// Reassign RaceResult entries, dropping duplicates.
		int raceResultsReassigned = 0;
		int raceResultsDropped = 0;
		for (var rr : raceResults) {
			affectedRaces.putIfAbsent(rr.getRace().getId(), rr.getRace());
			var conflict = raceResultRepository.findByRaceIdAndDriverId(
					rr.getRace().getId(), targetId);
			if (conflict.isPresent()) {
				log.info("Dropping duplicate RaceResult for race [{}] during merge of driver [{}] into [{}]",
						rr.getRace().getId(), sourceId, targetId);
				rr.getRace().getResults().remove(rr);
				racesWithDroppedResults.add(rr.getRace().getId());
				raceResultRepository.delete(rr);
				raceResultsDropped++;
			} else {
				rr.setDriver(target);
				raceResultRepository.save(rr);
				raceResultsReassigned++;
			}
		}

		// Reassign PsnAlias entries via repository (not via Driver.aliases collection).
		var aliases = psnAliasRepository.findByDriverId(sourceId);
		for (var alias : aliases) {
			alias.setDriver(target);
			psnAliasRepository.save(alias);
		}

		rosterRequests.findByDriverId(sourceId).forEach(request -> request.setDriver(target));

		// Transfer source PSN-ID as alias on target (idempotent).
		int psnIdCreated = 0;
		String sourcePsnId = source.getPsnId();
		if (psnAliasRepository.existsByAliasIgnoreCase(sourcePsnId)) {
			log.info("PSN alias '{}' already exists, skipping during merge of driver [{}] into [{}]",
					sanitize(sourcePsnId), sourceId, targetId);
		} else {
			psnAliasRepository.save(new PsnAlias(target, sourcePsnId));
			psnIdCreated = 1;
		}

		// Delete source driver — safe because all FKs are reassigned.
		accounts.moveAccount(source, target);
		driverRepository.delete(source);
		driverRepository.flush();
		affectedRaces.values().forEach(race -> {
			if (racesWithDroppedResults.contains(race.getId())) {
				scoringService.recomputeMatchScoresFromAllLegs(race);
			} else {
				scoringService.aggregateMatchScores(race);
			}
		});

		var result = new MergeResult(
				seasonDriversReassigned,
				raceLineupsReassigned,
				raceResultsReassigned,
				aliases.size() + psnIdCreated,
				seasonDriversDropped,
				raceLineupsDropped,
				raceResultsDropped
		);

		log.info("Driver merge complete: source=[{}] '{}', target=[{}] '{}', " +
						"seasonDrivers={} (dropped={}), raceLineups={} (dropped={}), " +
						"raceResults={} (dropped={}), aliases={}",
				source.getId(), source.getPsnId(),
				target.getId(), target.getPsnId(),
				result.seasonDrivers(), result.seasonDriversDropped(),
				result.raceLineups(), result.raceLineupsDropped(),
				result.raceResults(), result.raceResultsDropped(),
				result.aliasesReassigned());

		return result;
	}

	/**
	 * Stores the teams that registrations attribute to the source's results where the target's team differs or his row is a guest row. Throws
	 * BusinessRuleException for a result that has no team and would take over the other driver's, and when the merge would give a
	 * driver a second organisation in a season.
	 */
	private void keepResultTeams(Driver source, Driver target, List<RaceResult> sourceResults,
	                             List<RaceResult> targetResults, Set<UUID> racesScoredByTarget) {
		var seasonsToKeep = new LinkedHashSet<UUID>();
		for (var result : sourceResults) {
			var race = result.getRace();
			if (racesScoredByTarget.contains(race.getId())) continue;
			var team = requireOwnTeam(race, source, target);
			if (team != null && (!sameTeam(team, attributedTeam(race, target.getId())) || isGuest(race, target))) {
				seasonsToKeep.add(race.getMatchday().getSeason().getId());
			}
		}
		for (var result : targetResults) {
			requireOwnTeam(result.getRace(), target, source);
		}
		Stream.concat(sourceResults.stream(), targetResults.stream()).map(result -> result.getRace().getMatchday().getSeason()).distinct()
				.forEach(season -> requireOneOrganisation(season, source, target, sourceResults, targetResults));
		seasonsToKeep.forEach(seasonId -> transfers.keepAttribution(seasonId, source.getId()));
	}

	private void requireOneOrganisation(Season season, Driver source, Driver target, List<RaceResult> sourceResults, List<RaceResult> targetResults) {
		var sourceTeams = organisations.boundTeams(season, source.getId(), null);
		var targetTeams = organisations.boundTeams(season, target.getId(), null);
		var onlySource = missingFrom(season, sourceTeams, targetTeams);
		var onlyTarget = missingFrom(season, targetTeams, sourceTeams);
		if (onlySource.isPresent() && onlyTarget.isPresent()) {
			throw new BusinessRuleException(source.getPsnId() + " raced for " + onlySource.get().getShortName() + " and " + target.getPsnId()
					+ " for " + onlyTarget.get().getShortName() + " in " + season.getName() + ". A driver races for one organisation per season");
		}
		var targetRegistration = seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), target.getId());
		if (targetRegistration.isPresent()) {
			requireFittingRegistration(season, targetRegistration.get(), targetTeams, source, sourceTeams);
		} else {
			seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), source.getId())
					.ifPresent(kept -> requireFittingRegistration(season, kept, sourceTeams, target, targetTeams));
		}
		if (sourceTeams.isEmpty() == targetTeams.isEmpty()) return;
		var sourceStarts = regularStarts(season, source, sourceResults);
		var targetStarts = regularStarts(season, target, targetResults);
		if (sourceTeams.isEmpty()) {
			var kept = sourceStarts.stream().filter(start -> !hasResult(targetResults, start.race())
					&& (hasResult(sourceResults, start.race()) || raceLineupRepository.findByRaceIdAndDriverId(start.race().getId(), target.getId()).isEmpty())).toList();
			requireFittingStarts(season, source, kept, target, targetTeams, targetStarts);
		} else {
			var kept = targetStarts.stream()
					.filter(start -> hasResult(targetResults, start.race()) || !hasResult(sourceResults, start.race())).toList();
			requireFittingStarts(season, target, kept, source, sourceTeams, sourceStarts);
		}
	}

	/** The driver's starts of the season without guest starts; a result without a lineup row counts for his registration. */
	private List<RegularStart> regularStarts(Season season, Driver driver, List<RaceResult> results) {
		return Stream.concat(raceLineupRepository.findByDriverIdAndRaceMatchdaySeasonId(driver.getId(), season.getId()).stream().map(RaceLineup::getRace),
						results.stream().map(RaceResult::getRace).filter(race -> race.getMatchday().getSeason().getId().equals(season.getId())))
				.distinct().filter(race -> !isGuest(race, driver)).map(race -> new RegularStart(race, attributedTeam(race, driver.getId())))
				.filter(start -> start.team() != null).toList();
	}

	/** Refuses starts of a driver without binding results that contradict the other one's, unless that one has such a start himself. */
	private void requireFittingStarts(Season season, Driver driver, List<RegularStart> starts, Driver other, List<Team> otherTeams,
	                                  List<RegularStart> otherStarts) {
		var allowed = Stream.concat(otherTeams.stream(), otherStarts.stream().map(RegularStart::team)).toList();
		var foreign = starts.stream().filter(start -> missingFrom(season, List.of(start.team()), allowed).isPresent())
				.sorted(Comparator.comparing(start -> start.race().getMatchday().getSortIndex())).toList();
		if (foreign.isEmpty()) return;
		var team = foreign.getFirst().team();
		var matchdays = foreign.stream().filter(start -> sameTeam(start.team(), team)).map(start -> start.race().getMatchday().getLabelWithGroup())
				.distinct().collect(Collectors.joining(", "));
		throw new BusinessRuleException(driver.getPsnId() + " is in the lineup of " + team.getShortName() + " for " + matchdays + ", but "
				+ other.getPsnId() + " raced for " + otherTeams.getFirst().getShortName() + " in " + season.getName()
				+ ". Take " + driver.getPsnId() + " out there first");
	}

	private static boolean hasResult(List<RaceResult> results, Race race) {
		return results.stream().anyMatch(result -> result.getRace().getId().equals(race.getId()));
	}

	/** A registration that already differs from its own driver's results stays possible, because the merge does not cause it. */
	private void requireFittingRegistration(Season season, SeasonDriver kept, List<Team> ownTeams, Driver other, List<Team> otherTeams) {
		if (!ownTeams.isEmpty() || otherTeams.isEmpty() || missingFrom(season, List.of(kept.getTeam()), otherTeams).isEmpty()) return;
		throw new BusinessRuleException(kept.getDriver().getPsnId() + " is registered for " + kept.getTeam().getShortName() + ", but "
				+ other.getPsnId() + " raced for " + otherTeams.getFirst().getShortName() + " in " + season.getName()
				+ ". A driver races for one organisation per season");
	}

	private Optional<Team> missingFrom(Season season, List<Team> teams, List<Team> others) {
		return teams.stream().filter(team -> others.stream().noneMatch(other -> organisations.sameEntrant(season, team, other))).findFirst();
	}

	private Team requireOwnTeam(Race race, Driver scorer, Driver other) {
		var team = attributedTeam(race, scorer.getId());
		if (team == null && attributedTeam(race, other.getId()) != null) {
			throw new BusinessRuleException(scorer.getPsnId() + " has a result without a team in "
					+ race.getMatchday().getSeason().getName() + ", which would count for the team of " + other.getPsnId()
					+ ". Assign " + scorer.getPsnId() + " to a team of this season first");
		}
		return team;
	}

	private boolean isGuest(Race race, Driver driver) {
		return raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver.getId()).filter(RaceLineup::isGuest).isPresent();
	}

	private Team attributedTeam(Race race, UUID driverId) {
		return raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driverId).map(RaceLineup::getTeam)
				.or(() -> Optional.ofNullable(race.getMatchday())
						.flatMap(day -> seasonDriverRepository.findBySeasonIdAndDriverId(day.getSeason().getId(), driverId))
						.map(SeasonDriver::getTeam))
				.orElse(null);
	}

	private static boolean sameTeam(Team first, Team second) {
		return first != null && second != null && first.getId().equals(second.getId());
	}

	private record RegularStart(Race race, Team team) {}

	public record MergeResult(int seasonDrivers, int raceLineups, int raceResults, int aliasesReassigned,
	                          int seasonDriversDropped, int raceLineupsDropped, int raceResultsDropped) {
	}

	public record MergePreview(
			int seasonDriversToReassign, int seasonDriversDuplicate,
			int raceLineupsToReassign, int raceLineupsDuplicate,
			int raceResultsToReassign, int raceResultsDuplicate,
			int psnAliasesToReassign) {

		public int totalToReassign() {
			return seasonDriversToReassign + raceLineupsToReassign + raceResultsToReassign + psnAliasesToReassign;
		}

		public int totalDuplicates() {
			return seasonDriversDuplicate + raceLineupsDuplicate + raceResultsDuplicate;
		}
	}
}
