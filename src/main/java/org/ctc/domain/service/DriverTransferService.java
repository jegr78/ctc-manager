package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Moves a season driver to another team and into its roster; races he already scored in keep the old one. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriverTransferService {

    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceResultRepository results;
    private final RaceLineupRepository lineups;
    private final SeasonDriverRepository registrations;
    private final DriverOrganisationRule organisations;
    private final EntityManager entityManager;

    /**
     * Results without a lineup row take their team from the registration. If the driver has such results, the
     * move first stores a row for every result of the season without one, because readers take the stored rows
     * of a race or season as complete. The caller's transaction must be READ_COMMITTED to see results saved
     * while it waited for the season lock.
     *
     * @param confirmed whether an admin confirmed that the driver leaves his organisation; a sister team needs no
     *                  confirmation, and a result or an open start for the old organisation refuses the move anyway
     * @return the number of scored races in which the driver received such a row
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int transfer(SeasonDriver registration, Team team, boolean confirmed) {
        var seasonId = registration.getSeason().getId();
        var season = lockSeason(seasonId);
        entityManager.refresh(registration);
        var previous = registration.getTeam();
        if (previous.getId().equals(team.getId())) {
            registration.setInRoster(true);
            return 0;
        }
        var driver = registration.getDriver();
        refusal(season, driver, previous, team).ifPresent(reason -> {
            throw new BusinessRuleException(reason);
        });
        if (!confirmed && !organisations.sameEntrant(season, previous, team)) {
            throw new BusinessRuleException("Confirm that " + driver.getPsnId() + " moves from " + previous.getShortName()
                    + " to " + team.getShortName());
        }
        int kept = keepAttribution(seasonId, driver.getId());
        registration.setTeam(team);
        registration.setInRoster(true);
        log.info("Moved driver {} from team {} to {} in season {}, {} scored races keep the old team",
                driver.getId(), previous.getId(), team.getId(), seasonId, kept);
        return kept;
    }

    /**
     * Why {@link #transfer} would refuse even a confirmed move. It refreshes the registration; a caller that writes
     * afterwards holds the season lock.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> refusal(SeasonDriver registration, Team team) {
        entityManager.refresh(registration);
        return refusal(registration.getSeason(), registration.getDriver(), registration.getTeam(), team);
    }

    private Optional<String> refusal(Season season, Driver driver, Team previous, Team team) {
        return organisations.registrationRefusal(season, driver, team)
                .or(() -> organisations.sameEntrant(season, previous, team) ? Optional.empty() : openStart(season, driver, previous));
    }

    private Optional<String> openStart(Season season, Driver driver, Team team) {
        return lineupRefusal(driver, organisations.openStarts(season, driver.getId(), team).stream()
                .map(row -> new Fielded(row.getTeam(), row.getRace().getMatchday())));
    }

    /** A team whose lineup for a race of the matchday names the driver. */
    public record Fielded(Team team, Matchday matchday) {}

    /** The refusal that names each team with its matchdays, empty without a lineup. */
    static Optional<String> lineupRefusal(Driver driver, Stream<Fielded> lineups) {
        return describe(lineups).map(named -> driver.getPsnId() + " is in the lineup " + named + ". Take him out there first");
    }

    /** "of A for MD1, MD2 and of B for MD3", empty without a lineup. */
    public static Optional<String> describe(Stream<Fielded> lineups) {
        var matchdays = new LinkedHashMap<String, Set<String>>();
        lineups.sorted(Comparator.comparing(fielded -> fielded.matchday().getSortIndex()))
                .forEach(fielded -> matchdays.computeIfAbsent(fielded.team().getShortName(), name -> new LinkedHashSet<>())
                        .add(fielded.matchday().getLabelWithGroup()));
        if (matchdays.isEmpty()) return Optional.empty();
        return Optional.of(matchdays.entrySet().stream()
                .map(entry -> "of " + entry.getKey() + " for " + String.join(", ", entry.getValue()))
                .collect(Collectors.joining(" and ")));
    }

    /** Locks the season, then its races. */
    Season lockSeason(UUID seasonId) { return lockSeason(seasonId, RaceSelectionConcurrency.CHANGED); }

    /** Like {@link #lockSeason(UUID)}; a lock conflict is refused with the text {@code conflict}. */
    Season lockSeason(UUID seasonId, String conflict) {
        try {
            var season = seasons.findByIdForUpdate(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
            races.findBySeasonForSelectionUpdate(seasonId);
            return season;
        } catch (RuntimeException failure) {
            throw RaceSelectionConcurrency.translate(failure, conflict);
        }
    }

    /**
     * Stores the attributed team of every result of the season without a lineup row, if the driver has such results.
     * Call it under the season lock and before the driver's registration changes or disappears.
     *
     * @return the number of the driver's races that received a row
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int keepAttribution(UUID seasonId, UUID driverId) {
        var rows = lineups.findByRaceMatchdaySeasonId(seasonId);
        var fielded = rows.stream()
                .map(row -> new Start(row.getRace().getId(), row.getDriver().getId())).collect(Collectors.toSet());
        var missing = results.findByRaceMatchdaySeasonId(seasonId).stream()
                .filter(result -> !fielded.contains(new Start(result.getRace().getId(), result.getDriver().getId()))).toList();
        int kept = (int) missing.stream().filter(result -> result.getDriver().getId().equals(driverId)).count();
        if (kept == 0) {
            return 0;
        }
        var teams = registrations.findBySeasonId(seasonId).stream()
                .collect(Collectors.toMap(row -> row.getDriver().getId(), SeasonDriver::getTeam));
        for (var result : missing) {
            var team = teams.get(result.getDriver().getId());
            if (team != null) {
                var row = new RaceLineup(result.getRace(), result.getDriver(), team);
                row.setPsnId(psnIdOfAnotherLeg(rows, result));
                lineups.save(row);
            }
        }
        return kept;
    }

    private static String psnIdOfAnotherLeg(List<RaceLineup> rows, RaceResult result) {
        var legs = RaceLineupService.otherLegs(result.getRace()).stream().map(Race::getId).toList();
        return rows.stream().filter(row -> row.getPsnId() != null && row.getDriver().getId().equals(result.getDriver().getId())
                        && legs.contains(row.getRace().getId()))
                .min(Comparator.comparing(row -> row.getRace().getId())).map(RaceLineup::getPsnId).orElse(null);
    }

    private record Start(UUID raceId, UUID driverId) {}
}
