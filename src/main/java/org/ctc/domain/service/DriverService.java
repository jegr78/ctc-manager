package org.ctc.domain.service;

import static org.springframework.util.StringUtils.hasText;

import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PsnAlias;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriverService {

    private final DriverRepository driverRepository;
    private final PsnAliasRepository psnAliasRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final SeasonRepository seasonRepository;
    private final TeamRepository teamRepository;
    private final DriverTransferService transfers;
    private final DriverOrganisationRule organisations;
    private final RosterService roster;
    private final ApplicationEventPublisher events;

    /** One season of a driver; {@code removal} is what taking him out of the roster would do now, null unless he is in that of the active season. */
    public record SeasonRow(SeasonDriver registration, RosterService.Removal removal) {

        /** The question before a removal, null without one. */
        public String removalQuestion() {
            if (removal == null) return null;
            return "Remove " + registration.getDriver().getPsnId() + " from " + registration.getSeason().getDisplayLabel()
                    + (removal == RosterService.Removal.DEREGISTER ? "? He leaves the roster and is free for other teams."
                    : "? He stays registered, because he has results, and is no longer active.")
                    + (registration.getDriver().getDiscordUserId() == null ? " Check his Discord role by hand." : " His Discord role is removed too.");
        }
    }

    /**
     * Return value for driver edit form data.
     */
    public record DriverEditData(
            Driver driver,
            List<SeasonRow> seasonRows,
            List<Season> allSeasons,
            List<Team> allTeams
    ) {}

    @Transactional(readOnly = true)
    public List<Driver> findAll() {
        return driverRepository.findAll();
    }

    public List<Driver> findAllWithAliases() {
        return driverRepository.findAllWithAliases();
    }

    @Transactional(readOnly = true)
    public List<Driver> getMergeFormDrivers(UUID excludeDriverId) {
        return driverRepository.findAll().stream()
                .filter(d -> !d.getId().equals(excludeDriverId))
                .sorted(Comparator.comparing(Driver::getPsnId, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Transactional(readOnly = true)
    public Driver findById(UUID id) {
        return driverRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Driver", id));
    }

    @Transactional(readOnly = true)
    public Driver findDetailById(UUID id) {
        return driverRepository.findDetailById(id)
                .orElseThrow(() -> new EntityNotFoundException("Driver", id));
    }

    @Transactional(readOnly = true)
    public DriverEditData getEditFormData(UUID id) {
        var driver = findById(id);
        var seasonRows = seasonDriverRepository.findByDriverId(id).stream()
                .map(row -> new SeasonRow(row, row.isInRoster() && row.getSeason().isActive() ? roster.removal(row.getSeason(), id) : null)).toList();
        var allSeasons = seasonRepository.findAll();
        var allTeams = teamRepository.findAll();
        return new DriverEditData(driver, seasonRows, allSeasons, allTeams);
    }

    /**
     * Assigns the driver to the season's team and puts him into its roster; races he already scored in keep their team.
     * Throws BusinessRuleException when he may not race for its organisation or a move there is not confirmed.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String assignToSeason(UUID driverId, UUID seasonId, UUID teamId, boolean moveConfirmed) {
        var season = lockSeason(seasonId);
        var driver = findById(driverId);
        var team = teamRepository.findById(teamId)
                .orElseThrow(() -> new EntityNotFoundException("Team", teamId));

        var existing = seasonDriverRepository.findBySeasonIdAndDriverId(seasonId, driverId);
        String message = driver.getPsnId() + " assigned to " + team.getShortName() + " in " + season.getName();
        if (existing.isEmpty()) {
            organisations.requireInAdmin(season, driver, team, null);
            seasonDriverRepository.save(new SeasonDriver(season, driver, team));
            events.publishEvent(new RosterMoved(seasonId, driverId, null));
            return message;
        }
        var previous = existing.get().getTeam();
        boolean wasInRoster = existing.get().isInRoster();
        int kept = transfers.transfer(existing.get(), team, moveConfirmed);
        if (!wasInRoster || !previous.getId().equals(team.getId())) {
            events.publishEvent(new RosterMoved(seasonId, driverId, organisations.sameEntrant(season, previous, team) ? null : previous.getId()));
        }
        return kept == 0 ? message : message + ". " + kept + (kept == 1 ? " scored race keeps " : " scored races keep ")
                + previous.getShortName();
    }

    private Season lockSeason(UUID seasonId) {
        try {
            return seasonRepository.findByIdForUpdate(seasonId)
                    .orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
        } catch (RuntimeException failure) {
            throw RaceSelectionConcurrency.translate(failure);
        }
    }

    @Transactional
    public void delete(UUID id) {
        var driver = findById(id);
        try {
            driverRepository.delete(driver);
            driverRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new BusinessRuleException("Cannot delete driver '" + driver.getPsnId()
                    + "' because it is still referenced by other entities.");
        }
    }

    /** Throws BusinessRuleException when a unique PSN ID or alias is taken. */
    @Transactional
    public Driver save(UUID id, String psnId, String nickname, boolean active, List<String> aliases) {
        psnId = psnId.trim();
        Driver driver;
        if (id != null) {
            driver = driverRepository.findById(id)
                    .orElseThrow(() -> new EntityNotFoundException("Driver", id));
            driver.setPsnId(psnId);
            driver.setNickname(nickname);
            driver.setActive(active);
        } else {
            driver = new Driver(psnId, nickname);
            driver.setActive(active);
        }

        syncAliases(driver, aliases);

        try {
            return driverRepository.saveAndFlush(driver);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessRuleException("PSN ID '" + psnId + "' or one of the aliases is already in use");
        }
    }

    /**
     * Makes the PSN ID the current one and keeps the old one as alias; a nickname equal to the old ID follows.
     * Throws BusinessRuleException when another driver holds it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void rename(Driver driver, String psnId) {
        String wanted = psnId.trim();
        String previous = driver.getPsnId();
        if (wanted.equals(previous)) {
            return;
        }
        validatePsnId(driver.getId(), wanted).ifPresent(reason -> {
            throw new BusinessRuleException(reason);
        });
        driver.getAliases().removeIf(alias -> alias.getAlias().equalsIgnoreCase(wanted));
        driver.setPsnId(wanted);
        if (driver.getNickname().equals(previous)) {
            driver.setNickname(wanted);
        }
        if (!previous.equalsIgnoreCase(wanted)) {
            driver.addAlias(previous);
        }
        log.info("Renamed driver {}", driver.getId());
    }

    /** The reason another driver blocks the PSN ID, empty when it is free. */
    public Optional<String> validatePsnId(UUID driverId, String psnId) {
        String wanted = psnId.trim();
        return driverRepository.findByPsnIdIgnoreCase(wanted).filter(other -> !other.getId().equals(driverId))
                .map(other -> "PSN ID '" + wanted + "' is already used by " + other.getPsnId())
                .or(() -> psnAliasRepository.findByAliasIgnoreCase(wanted).map(PsnAlias::getDriver)
                        .filter(other -> !other.getId().equals(driverId))
                        .map(other -> "PSN ID '" + wanted + "' is already an alias of " + other.getPsnId()));
    }

    /** Checks aliases against the PSN ID submitted with them, so a renamed driver may keep his old ID as alias. */
    public List<String> validateAliases(UUID driverId, String psnId, List<String> aliases) {
        var errors = new ArrayList<String>();
        var seen = new HashSet<String>();

        for (String submitted : aliases) {
			if (!hasText(submitted)) {
				continue;
			}

            String alias = submitted.trim();
            String normalized = alias.toLowerCase();

            // Duplicate within form
            if (!seen.add(normalized)) {
                errors.add("Duplicate alias: " + alias);
                continue;
            }

            if (alias.equalsIgnoreCase(psnId.trim())) {
                errors.add("Alias '" + alias + "' is already used as PSN ID by " + psnId.trim());
                continue;
            }

            // Conflicts with another driver's PSN ID
            var psnMatch = driverRepository.findByPsnIdIgnoreCase(alias).filter(other -> !other.getId().equals(driverId));
            if (psnMatch.isPresent()) {
                errors.add("Alias '" + alias + "' is already used as PSN ID by " + psnMatch.get().getPsnId());
                continue;
            }

            // Conflicts with another driver's alias
            var aliasMatch = psnAliasRepository.findByAliasIgnoreCase(alias);
            if (aliasMatch.isPresent() && !aliasMatch.get().getDriver().getId().equals(driverId)) {
                errors.add("Alias '" + alias + "' is already used by " + aliasMatch.get().getDriver().getPsnId());
            }
        }

        return errors;
    }

    private void syncAliases(Driver driver, List<String> formAliases) {
        var desired = formAliases != null
                ? formAliases.stream().filter(a -> hasText(a)).map(String::trim).toList()
                : List.<String>of();

        // Remove aliases no longer in form
        driver.getAliases().removeIf(existing ->
                desired.stream().noneMatch(d -> d.equalsIgnoreCase(existing.getAlias())));

        // Add new aliases
        var currentAliases = driver.getAliases().stream()
                .map(a -> a.getAlias().toLowerCase())
                .collect(Collectors.toSet());

        for (String alias : desired) {
            if (!currentAliases.contains(alias.toLowerCase())) {
                driver.addAlias(alias);
            }
        }
    }
}
