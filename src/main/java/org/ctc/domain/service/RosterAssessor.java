package org.ctc.domain.service;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.RosterRequest;
import org.ctc.domain.model.RosterRequestKind;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonDriver;
import org.ctc.domain.model.Team;
import org.ctc.domain.picks.RosterChange;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.RosterAssessor.Assessment.State;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.function.SingletonSupplier;

/** Says what a change to the roster of an organisation would do now. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RosterAssessor {

	private final DriverRepository drivers;
	private final SeasonDriverRepository registrations;
	private final DriverMatchingService matching;
	private final DriverSearchService search;
	private final DriverService driverService;
	private final DriverOrganisationRule organisations;
	private final RosterService roster;
	private final DriverTransferService transfers;

	/**
	 * What a change would do.
	 *
	 * @param token   identifies the state, two equal tokens of one change mean the same effect
	 * @param text    for REFUSED and DONE a sentence with the reason, otherwise a note to stand behind the change
	 * @param similar the drivers a new one could be, only for NEW_SIMILAR
	 * @param from    the ID of the team the driver leaves, only for MOVE
	 */
	public record Assessment(State state, String token, String text, List<DriverSearchService.Hit> similar, UUID from) {
		public enum State { FREE, NEW, NEW_SIMILAR, MOVE, BRING_BACK, DEREGISTER, DEACTIVATE, RENAME, REFUSED, DONE }

		private static final EnumSet<State> SINGLE = EnumSet.of(State.NEW_SIMILAR, State.MOVE, State.REFUSED, State.DONE);

		public Assessment { similar = List.copyOf(similar); }

		/** Whether management may approve the change together with others. */
		public boolean collective() { return !SINGLE.contains(state); }
	}

	/** The assessment for management, which names other teams and drivers. */
	public Assessment assess(Season season, Team team, RosterChange change) {
		return assess(season, team, change, false, search::directory);
	}

	/** The assessments for management of several stored requests, by the ID of the request. */
	public Map<UUID, Assessment> assessAll(List<RosterRequest> requests) {
		var directory = SingletonSupplier.of(search::directory);
		return requests.stream().collect(Collectors.toMap(RosterRequest::getId, request ->
				assess(request.getSeason(), request.getTeam(), RosterChange.of(request), false, directory)));
	}

	/**
	 * The assessment for the channel of {@code team}, without what other teams planned and who has a PSN ID.
	 *
	 * @param team the team the channel is bound to, because only its lineups and those of its sub-teams may be named
	 */
	public Assessment assessForTeam(Season season, Team team, RosterChange change) {
		return assess(season, team, change, true, search::directory);
	}

	private Assessment assess(Season season, Team team, RosterChange change, boolean forTeam, Supplier<DriverSearchService.Directory> directory) {
		boolean typed = change.kind() == RosterRequestKind.ADD && change.driverId() == null;
		var driver = (typed ? matching.findExactDriver(change.psnId().strip())
				: drivers.findById(change.driverId())).orElse(null);
		if (driver == null) return typed ? newDriver(change.psnId(), directory) : assessment(State.REFUSED, "This driver no longer exists");
		var registration = registrations.findBySeasonIdAndDriverId(season.getId(), driver.getId()).orElse(null);
		boolean own = registration != null && organisations.sameEntrant(season, registration.getTeam(), team);
		return switch (change.kind()) {
			case ADD -> own ? bringBack(driver, registration) : add(season, team, driver, registration, forTeam);
			case BRING_BACK -> own ? bringBack(driver, registration) : notRegistered(season, team, driver, registration, forTeam);
			case REMOVE -> own || registration == null ? remove(season, team, driver, registration, forTeam)
					: notRegistered(season, team, driver, registration, forTeam);
			case RENAME -> rename(driver, change.psnId().strip(), forTeam,
					own ? null : notRegistered(season, team, driver, registration, forTeam));
		};
	}

	private Assessment newDriver(String psnId, Supplier<DriverSearchService.Directory> directory) {
		var similar = search.search(psnId, directory).similar();
		if (similar.isEmpty()) return assessment(State.NEW, "new driver");
		var ids = similar.stream().map(DriverSearchService.Hit::driverId).sorted().toArray(UUID[]::new);
		return new Assessment(State.NEW_SIMILAR, token(State.NEW_SIMILAR, ids), "new driver, but similar names exist", similar, null);
	}

	private Assessment add(Season season, Team team, Driver driver, SeasonDriver elsewhere, boolean forTeam) {
		var refusal = forTeam ? organisations.registrationRefusalForTeam(season, driver, team)
				: elsewhere == null ? organisations.registrationRefusal(season, driver, team) : transfers.refusal(elsewhere, team);
		if (refusal.isPresent()) return assessment(State.REFUSED, refusal.get(), driver.getId());
		if (elsewhere == null) return assessment(State.FREE, "known driver " + driver.getPsnId() + " joins the roster", driver.getId());
		var from = elsewhere.getTeam();
		return new Assessment(State.MOVE, token(State.MOVE, driver.getId(), from.getId()), forTeam ? "management checks the change of team"
				: driver.getPsnId() + " moves from " + from.getShortName() + " to " + mainTeam(season, team), List.of(), from.getId());
	}

	private Assessment bringBack(Driver driver, SeasonDriver registration) {
		return registration.isInRoster() ? assessment(State.DONE, driver.getPsnId() + " is already in the roster", driver.getId())
				: assessment(State.BRING_BACK, driver.getPsnId() + " comes back into the roster", driver.getId());
	}

	private Assessment remove(Season season, Team team, Driver driver, SeasonDriver registration, boolean forTeam) {
		if (registration == null) return assessment(State.DONE, driver.getPsnId() + " is not in the roster", driver.getId());
		if (!registration.isInRoster()) return assessment(State.DONE, driver.getPsnId() + " is no longer active", driver.getId());
		var refusal = forTeam ? roster.removalRefusalForTeam(registration, team) : roster.removalRefusal(registration);
		if (refusal.isPresent()) return assessment(State.REFUSED, refusal.get(), driver.getId());
		return switch (roster.removal(season, driver.getId())) {
			case DEREGISTER -> assessment(State.DEREGISTER, "has no results, leaves the roster", driver.getId());
			case DEACTIVATE -> assessment(State.DEACTIVATE, "has results, is no longer active and stays bound to the team", driver.getId());
		};
	}

	private Assessment rename(Driver driver, String wanted, boolean forTeam, Assessment notRegistered) {
		if (wanted.equals(driver.getPsnId())) return assessment(State.DONE, wanted + " already has this PSN ID", driver.getId());
		if (notRegistered != null) return notRegistered;
		return driverService.validatePsnId(driver.getId(), wanted)
				.map(taken -> assessment(State.REFUSED, forTeam
						? wanted + " is already used by another driver. Ask management to check whether both are the same person" : taken, driver.getId()))
				.orElseGet(() -> assessment(State.RENAME, "new PSN ID " + wanted, driver.getId()));
	}

	private static Assessment notRegistered(Season season, Team team, Driver driver, SeasonDriver elsewhere, boolean forTeam) {
		String main = mainTeam(season, team);
		return assessment(State.REFUSED, driver.getPsnId() + (forTeam || elsewhere == null ? " is not registered for " + main
				: " is registered for " + elsewhere.getTeam().getShortName() + ", not for " + main), driver.getId());
	}

	private static String mainTeam(Season season, Team team) {
		return season.activeTeam(team).getParentOrSelf().getShortName();
	}

	private static Assessment assessment(State state, String text, UUID... subjects) {
		return new Assessment(state, token(state, subjects), text, List.of(), null);
	}

	private static String token(State state, UUID... subjects) {
		return Stream.concat(Stream.of(state), Arrays.stream(subjects)).map(Objects::toString).collect(Collectors.joining(":"));
	}
}
