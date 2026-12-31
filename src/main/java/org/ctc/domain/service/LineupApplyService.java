package org.ctc.domain.service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.springframework.stereotype.Service;

/**
 * Writes the latest revision of a lineup submission into the leg's {@code RaceLineup} rows. Only rows of the fielding
 * side are replaced, except one that alone names the team of a scored driver; the opponent's rows and every guest row
 * stay, and score aggregation runs afterwards. Every applied driver without a registration this season is registered for
 * the main team, and one who had left the roster is in it again.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LineupApplyService {
    private final PickWriteExecutor writes;
    private final ScoreWriteLockService locks;
    private final EntityManager entityManager;
    private final LineupSubmissionRepository submissions;
    private final LineupSubmissionRevisionRepository revisions;
    private final RaceLineupRepository lineups;
    private final DriverRepository drivers;
    private final SeasonDriverRepository seasonDrivers;
    private final RaceLineupService raceLineups;
    private final LineupOverlapService overlaps;
    private final DriverOrganisationRule organisations;
    private final DriverTransferService transfers;
    private final RosterService rosters;
    private final PickSessionEpoch epoch;
    private final Clock clock;

    /**
     * @param links          for each proposed PSN ID (lower case), an existing driver to use; a missing key creates
     *                       the driver
     * @param moves          for each driver whose move from another organisation an admin confirmed, the team he was
     *                       registered for then; it counts only while he still is, and a driver who needs no move
     *                       keeps his registration
     * @param resultsConsent required when the leg already has results
     * @return notes for the admin, such as the drivers who moved or are in the roster again
     */
    public List<String> apply(UUID submissionId, long expectedVersion, int revisionNumber, Map<String, UUID> links,
                              Map<UUID, UUID> moves, boolean resultsConsent, ManagementPickActor actor) {
        String actorId = LineupSubmissionService.managementActor(actor);
        return writes.executeReadCommitted(() -> {
            if (actor.generation() != null && !actor.generation().equals(epoch.managementGeneration())) {
                throw new BusinessRuleException("This management form was reset by a restore or application restart; reload its current version");
            }
            var submission = submissions.findById(submissionId).orElseThrow(() -> new BusinessRuleException("Lineup submission is unavailable"));
            var raceId = submission.getRace().getId();
            locks.lockRace(raceId);
            entityManager.refresh(submission, LockModeType.PESSIMISTIC_WRITE);
            submission.requireVersion(expectedVersion);
            if (revisionNumber != submission.getLatestRevisionNumber()) throw new BusinessRuleException("Only the latest revision can be applied; reload the submission");
            var race = submission.getRace();
            var team = PickAccessService.participant(race, submission.getTeam().getId());
            if (!LineupTargetRules.isOpenTarget(race, team) && race.getResults().isEmpty()) {
                throw new BusinessRuleException("The team no longer plays this race");
            }
            if (!race.getResults().isEmpty() && !resultsConsent) {
                throw new BusinessRuleException("This race already has results; confirm that the lineup should change anyway");
            }
            var lineup = revisions.findBySubmissionIdAndRevisionNumber(submissionId, revisionNumber)
                    .orElseThrow(() -> new BusinessRuleException("Lineup revision is unavailable")).lineup();

            var roster = new HashMap<UUID, UUID>();
            var guests = new HashMap<UUID, UUID>();
            var fielded = new ArrayList<RaceLineup>();
            var rows = lineups.findByRaceId(raceId);
            for (var row : rows) {
                if (!LineupTargetRules.competes(race, row.getTeam())) continue;
                if (row.isGuest()) guests.put(row.getDriver().getId(), row.getTeam().getId());
                else if (!LineupTargetRules.fieldingSide(row, race, team)) roster.put(row.getDriver().getId(), row.getTeam().getId());
                else fielded.add(row);
            }
            var applying = new LinkedHashMap<UUID, String>();
            var applied = new ArrayList<Driver>();
            for (var entry : lineup.entries()) {
                var driver = entry.proposed() ? resolve(entry.psnId(), entry.displayName(), links, team)
                        : drivers.findById(entry.driverId()).orElseThrow(() -> new BusinessRuleException(entry.psnId() + " no longer exists; correct the lineup first"));
                var earlier = applying.putIfAbsent(driver.getId(), entry.psnId());
                if (earlier != null) throw new BusinessRuleException(earlier + " and " + entry.psnId() + " are the same driver; link each proposal to a driver outside this lineup");
                if (roster.containsKey(driver.getId())) throw new BusinessRuleException(driver.getPsnId() + " is in the opponent's lineup for this race");
                if (guests.containsKey(driver.getId())) throw new BusinessRuleException(driver.getPsnId() + " is already a guest in this race");
                if (rows.stream().noneMatch(row -> row.getDriver().getId().equals(driver.getId()))) requireOwnResult(race, team, driver);
                applied.add(driver);
                roster.put(driver.getId(), team.getId());
            }
            organisations.requireInAdmin(race, organisations.starts(race, team, applied));
            var messages = new ArrayList<String>();
            for (var row : fielded) {
                if (applying.containsKey(row.getDriver().getId()) || !attributesResult(race, row)) continue;
                roster.put(row.getDriver().getId(), row.getTeam().getId());
                messages.add(row.getDriver().getPsnId() + " stays in the lineup for " + row.getTeam().getShortName()
                        + " because his result would count for another team");
            }
            raceLineups.saveLineup(raceId, roster, guests);
            // The stored rows come first, so this race no longer counts for the team a driver leaves.
            for (var driver : applied) register(race.getMatchday().getSeason(), driver, team, moves).ifPresent(messages::add);
            messages.addAll(overlaps.foreignWarnings(race, team, applying.keySet()));
            submission.apply(revisionNumber, clock.instant(), actorId);
            submissions.save(submission);
            log.info("Applied lineup revision {} for team {} in race {}", revisionNumber, team.getId(), raceId);
            return List.copyOf(messages);
        });
    }

    /** Rejects a driver whose registration counts his result for the other side; a scorer without registration stays assignable. */
    private void requireOwnResult(Race race, Team team, Driver driver) {
        var home = race.getHomeTeam();
        race.getResults().stream().filter(result -> result.getDriver().getId().equals(driver.getId())).findFirst()
                .filter(result -> seasonDrivers.findBySeasonIdAndDriverId(race.getMatchday().getSeason().getId(), driver.getId()).isPresent())
                .map(result -> ScoringService.isDriverInTeam(result, race, home.getId(), null))
                .filter(countsForHome -> countsForHome != team.getId().equals(home.getId()))
                .ifPresent(countsForHome -> {
                    throw new BusinessRuleException(driver.getPsnId() + " already scored for the opponent in this race; correct his team in the race lineup first");
                });
    }

    /** Whether the driver's result would count for another team, or for none, without this row. */
    private boolean attributesResult(Race race, RaceLineup row) {
        var driverId = row.getDriver().getId();
        return race.getResults().stream().anyMatch(result -> result.getDriver().getId().equals(driverId))
                && seasonDrivers.findBySeasonIdAndDriverId(race.getMatchday().getSeason().getId(), driverId)
                .filter(registration -> registration.getTeam().getId().equals(row.getTeam().getId())).isEmpty();
    }

    private Driver resolve(String psnId, String displayName, Map<String, UUID> links, Team team) {
        var linked = links.get(psnId.toLowerCase(Locale.ROOT));
        if (linked != null) {
            return drivers.findById(linked).orElseThrow(() -> new BusinessRuleException("The linked driver for " + psnId + " no longer exists"));
        }
        if (drivers.findByPsnIdIgnoreCase(psnId).isPresent()) {
            throw new BusinessRuleException(psnId + " already exists; link the existing driver instead of creating one");
        }
        var created = drivers.save(new Driver(psnId, displayName == null ? psnId : displayName));
        log.info("Created driver {} from a lineup submission for team {}", created.getId(), team.getId());
        return created;
    }

    /**
     * Registers the driver for the main team unless he belongs to the organisation already, and brings him back into its
     * roster; returns a note on a move or a return.
     */
    private Optional<String> register(Season season, Driver driver, Team team, Map<UUID, UUID> moves) {
        var main = team.getParentOrSelf();
        var registration = seasonDrivers.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElse(null);
        if (registration == null) {
            organisations.requireInAdmin(season, driver, main, null);
            seasonDrivers.save(new SeasonDriver(season, driver, main));
            log.info("Registered driver {} for team {} in season {}", driver.getId(), main.getId(), season.getId());
            return Optional.empty();
        }
        entityManager.refresh(registration);
        var previous = registration.getTeam();
        if (organisations.sameEntrant(season, previous, team)) {
            if (registration.isInRoster()) return Optional.empty();
            rosters.bringBack(registration);
            return Optional.of(driver.getPsnId() + " is in the roster again");
        }
        transfers.transfer(registration, main, previous.getId().equals(moves.get(driver.getId())));
        return Optional.of(driver.getPsnId() + " moved from " + previous.getShortName() + " to " + main.getShortName());
    }
}
