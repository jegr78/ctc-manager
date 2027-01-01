package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload.Entry;
import org.ctc.domain.model.LineupSubmissionRevision;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.DriverTransferService.Fielded;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Puts a driver into the roster of an organisation for one season, takes him out and brings him back. */
@Slf4j
@Service
@RequiredArgsConstructor
public class RosterService {

	private final DriverRepository drivers;
	private final SeasonDriverRepository registrations;
	private final LineupSubmissionRevisionRepository revisions;
	private final DriverMatchingService matching;
	private final DriverOrganisationRule organisations;
	private final DriverTransferService transfers;
	private final EntityManager entityManager;
	private final ApplicationEventPublisher events;

	/** Deregistering frees the driver for other teams; a deactivated driver stays bound to his organisation. */
	public enum Removal { DEREGISTER, DEACTIVATE }

	/** Creates a driver, whose nickname is the PSN ID without a display name. Throws BusinessRuleException when the PSN ID is taken. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Driver createDriver(String psnId, String displayName) {
		if (drivers.findByPsnIdIgnoreCase(psnId).isPresent()) {
			throw new BusinessRuleException(psnId + " already exists; link the existing driver instead of creating one");
		}
		var created = drivers.save(new Driver(psnId, displayName == null ? psnId : displayName));
		log.info("Created driver {}", created.getId());
		return created;
	}

	/**
	 * Registers the driver for the main team unless he belongs to the organisation already, and brings him back into its
	 * roster, under the season lock of the caller, whose transaction must be READ_COMMITTED.
	 *
	 * @param movedFrom the team of another organisation that an admin confirmed he leaves, or null; it counts only while
	 *                  he is registered there
	 * @return a note on a move or a return
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<String> register(Season season, Driver driver, Team team, UUID movedFrom) {
		var main = team.getParentOrSelf();
		var registration = registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElse(null);
		if (registration == null) {
			organisations.requireInAdmin(season, driver, main, null);
			registrations.save(new SeasonDriver(season, driver, main));
			log.info("Registered driver {} for team {} in season {}", driver.getId(), main.getId(), season.getId());
			events.publishEvent(new RosterMoved(season.getId(), driver.getId(), null));
			return Optional.empty();
		}
		entityManager.refresh(registration);
		var previous = registration.getTeam();
		if (organisations.sameEntrant(season, previous, team)) {
			if (registration.isInRoster()) return Optional.empty();
			bringBack(registration);
			return Optional.of(driver.getPsnId() + " is in the roster again");
		}
		transfers.transfer(registration, main, previous.getId().equals(movedFrom));
		events.publishEvent(new RosterMoved(season.getId(), driver.getId(), previous.getId()));
		return Optional.of(driver.getPsnId() + " moved from " + previous.getShortName() + " to " + main.getShortName());
	}

	/** What a removal would do now. */
	public Removal removal(Season season, UUID driverId) {
		return organisations.boundTeams(season, driverId, null).isEmpty() ? Removal.DEREGISTER : Removal.DEACTIVATE;
	}

	/** Why the driver cannot be removed now, empty if possible. */
	public Optional<String> removalRefusal(SeasonDriver registration) {
		return removalRefusal(registration.getDriver(), openStored(registration), openSubmitted(registration));
	}

	/**
	 * {@link #removalRefusal(SeasonDriver)} for the channel of {@code team}, which names only the lineups that
	 * {@code /lineup} serves there.
	 */
	public Optional<String> removalRefusalForTeam(SeasonDriver registration, Team team) {
		var driver = registration.getDriver();
		var stored = openStored(registration);
		var submitted = openSubmitted(registration);
		return removalRefusal(driver, served(stored, team), served(submitted, team))
				.or(() -> stored.isEmpty() && submitted.isEmpty() ? Optional.empty()
						: Optional.of(driver.getPsnId() + " is in a lineup for an unfinished race. Take him out there first"));
	}

	private static List<Fielded> served(List<Fielded> lineups, Team bound) {
		return lineups.stream().filter(lineup -> LineupTargetRules.serves(bound.getId(), lineup.team())).toList();
	}

	private static Optional<String> removalRefusal(Driver driver, List<Fielded> stored, List<Fielded> submitted) {
		if (stored.isEmpty()) {
			return DriverTransferService.describe(submitted.stream())
					.map(named -> driver.getPsnId() + " is in the submitted lineup " + named + ". Correct it first");
		}
		return DriverTransferService.lineupRefusal(driver, Stream.concat(stored.stream(), submitted.stream()));
	}

	/**
	 * Removes the driver under the season lock of the caller, whose transaction must be READ_COMMITTED. Throws
	 * BusinessRuleException when he is in an open lineup or the effect differs from {@code shown}.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void remove(SeasonDriver registration, Removal shown) {
		entityManager.refresh(registration);
		removalRefusal(registration).ifPresent(reason -> {
			throw new BusinessRuleException(reason);
		});
		var season = registration.getSeason();
		var driver = registration.getDriver();
		if (removal(season, driver.getId()) != shown) {
			throw new BusinessRuleException("The situation of " + driver.getPsnId() + " changed. Check again what a removal does");
		}
		events.publishEvent(new RosterMoved(season.getId(), driver.getId(), registration.getTeam().getId()));
		if (shown == Removal.DEACTIVATE) {
			registration.setInRoster(false);
			log.info("Deactivated driver {} in season {}", driver.getId(), season.getId());
			return;
		}
		transfers.keepAttribution(season.getId(), driver.getId());
		season.getSeasonDrivers().remove(registration);
		driver.getSeasonDrivers().remove(registration);
		registrations.delete(registration);
		log.info("Deregistered driver {} from season {}", driver.getId(), season.getId());
	}

	/** Puts the driver into the roster again, under the season lock of the caller. */
	@Transactional(propagation = Propagation.MANDATORY)
	public void bringBack(SeasonDriver registration) {
		entityManager.refresh(registration);
		registration.setInRoster(true);
		events.publishEvent(new RosterMoved(registration.getSeason().getId(), registration.getDriver().getId(), null));
		log.info("Brought driver {} back in season {}", registration.getDriver().getId(), registration.getSeason().getId());
	}

	/** {@link #remove} with its own lock; returns the success message. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String removeFromSeason(UUID driverId, UUID seasonId, Removal shown) {
		var registration = lockedRegistration(driverId, seasonId);
		remove(registration, shown);
		return registration.getDriver().getPsnId() + (shown == Removal.DEREGISTER ? " left " : " is no longer active in ")
				+ registration.getSeason().getDisplayLabel();
	}

	/** {@link #bringBack(SeasonDriver)} with its own lock; returns the success message. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String bringBack(UUID driverId, UUID seasonId) {
		var registration = lockedRegistration(driverId, seasonId);
		bringBack(registration);
		return registration.getDriver().getPsnId() + " is in the roster of " + registration.getTeam().getShortName() + " again";
	}

	private SeasonDriver lockedRegistration(UUID driverId, UUID seasonId) {
		var season = transfers.lockSeason(seasonId);
		var driver = drivers.findById(driverId).orElseThrow(() -> new EntityNotFoundException("Driver", driverId));
		return registrations.findBySeasonIdAndDriverId(seasonId, driverId)
				.orElseThrow(() -> new BusinessRuleException(driver.getPsnId() + " is not registered in " + season.getDisplayLabel()));
	}

	/** The organisation's stored lineups for unfinished races that name the driver. */
	private List<Fielded> openStored(SeasonDriver registration) {
		return organisations.openStarts(registration.getSeason(), registration.getDriver().getId(), registration.getTeam())
				.stream().map(row -> new Fielded(row.getTeam(), row.getRace().getMatchday())).toList();
	}

	/** The organisation's submitted lineups for unfinished races whose latest revision names the driver. */
	private List<Fielded> openSubmitted(SeasonDriver registration) {
		var season = registration.getSeason();
		var driverId = registration.getDriver().getId();
		var unfinished = organisations.unfinished(season);
		var latest = revisions.findLatestBySeasonId(season.getId()).stream()
				.filter(revision -> organisations.sameEntrant(season, revision.getSubmission().getTeam(), registration.getTeam()))
				.filter(revision -> unfinished.test(revision.getSubmission().getRace())).toList();
		var byName = matching.findExactDrivers(latest.stream()
				.flatMap(revision -> revision.lineup().proposed().stream()).map(Entry::psnId).toList());
		return latest.stream().filter(revision -> revision.lineup().entries().stream().anyMatch(entry -> entry.proposed()
						? byName.containsKey(entry.psnId()) && byName.get(entry.psnId()).getId().equals(driverId)
						: entry.driverId().equals(driverId)))
				.map(LineupSubmissionRevision::getSubmission)
				.map(submission -> new Fielded(submission.getTeam(), submission.getRace().getMatchday())).toList();
	}
}
