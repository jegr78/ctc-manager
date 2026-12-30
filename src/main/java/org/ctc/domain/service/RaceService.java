package org.ctc.domain.service;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.TeamCardService;
import org.ctc.discord.event.MatchScheduleFieldsChangedEvent;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class RaceService {
    private final ScoreWriteLockService scoreLocks;

	static final String NO_RACE_SCORING = "This phase has no race scoring. Set one on the phase before entering results.";

	private final RaceRepository raceRepository;
	private final MatchRepository matchRepository;
	private final MatchdayRepository matchdayRepository;
	private final SeasonRepository seasonRepository;
	private final TeamRepository teamRepository;
	private final DriverRepository driverRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final CarRepository carRepository;
	private final TrackRepository trackRepository;
	private final SeasonTeamRepository seasonTeamRepository;
	private final ScoringService scoringService;
	private final TeamCardService teamCardService;
	private final RaceCalendarService raceCalendarService;
	private final ApplicationEventPublisher eventPublisher;
    private final RaceCarSelectionService carSelections;
    private final RaceSettingsApplicationService settingsApplication;
    private final PickLifecycleGuard pickGuard;
    private final IncidentLifecycleGuard incidentGuard;
    private final RacePenaltyLifecycleGuard penaltyGuard;
    private final RaceDisqualificationLifecycleGuard disqualificationGuard;
    private final RaceDisqualificationService disqualifications;
    private final RaceTrackSelectionService trackSelections;
    private final MatchGroupService matchGroups;
	private final DriverOrganisationRule organisations;

	public RaceListData getRaceListData(UUID matchdayId, UUID seasonId) {
		List<Race> races;
		Matchday matchday = null;
		UUID selectedSeasonId = null;

		if (matchdayId != null) {
			races = raceRepository.findByMatchdayId(matchdayId);
			matchday = matchdayRepository.findById(matchdayId).orElse(null);
		} else if (seasonId != null) {
			races = raceRepository.findByMatchdaySeasonId(seasonId);
			selectedSeasonId = seasonId;
		} else {
			races = raceRepository.findAll();
		}

		var raceIds = races.stream().map(Race::getId).toList();
		raceRepository.findWithResultsByIdIn(raceIds);
		raceRepository.findWithPenaltyRevisionsByIdIn(raceIds);
		var lineups = scoringService.lineupsByRace(raceIds);
		var recordedLegs = raceRepository.findIdsWithRecordedLegs(races.stream()
				.filter(race -> race.getResults().isEmpty() && race.getHomeScore() != null && race.getAwayScore() != null)
				.map(Race::getId).toList());
		var raceScores = new HashMap<UUID, int[]>();
		for (var race : races) {
            if (WalkoverScoring.isWalkover(race) || !race.getResults().isEmpty()) {
                var totals = scoringService.calculateRaceTotals(race, race.getHomeTeam() == null ? null : race.getHomeTeam().getId(), lineups);
                raceScores.put(race.getId(), new int[]{totals.home().official(), totals.away().official()});
			} else if (race.getHomeScore() != null && race.getAwayScore() != null && !recordedLegs.contains(race.getId())) {
				// Fallback to match scores if no RaceResults exist
				raceScores.put(race.getId(), new int[]{race.getHomeScore(), race.getAwayScore()});
			}
		}

		return new RaceListData(races, raceScores, matchday, selectedSeasonId, seasonRepository.findAll(),
                RaceCarPresentation.forRaces(races));
	}

	public RaceDetailData getRaceDetailData(UUID raceId) {
		var race = raceRepository.findById(raceId).orElseThrow();

		int homeTotal = 0;
		int awayTotal = 0;
        RacePenaltyTotals penaltyTotals = RacePenaltyTotals.calculate(0, 0, 0, 0);
		Map<UUID, String> driverTeamMap = null;
		Map<UUID, Boolean> guestDriverMap = null;
		var driverPsnIds = new HashMap<UUID, String>();

		if ((WalkoverScoring.isWalkover(race) || !race.getResults().isEmpty()) && race.getHomeTeam() != null) {
            var totals = scoringService.calculateRaceTotals(race, race.getHomeTeam().getId());
            penaltyTotals = totals;
            homeTotal = totals.home().official();
            awayTotal = totals.away().official();

			var sid = race.getMatchday().getSeason().getId();
			driverTeamMap = new HashMap<>();
			guestDriverMap = new HashMap<>();
			for (var result : race.getResults()) {
				var lineup = raceLineupRepository.findByRaceIdAndDriverId(race.getId(), result.getDriver().getId());
				var teamName = lineup
						.map(rl -> rl.getTeam().getShortName())
						.orElseGet(() -> result.getDriver().getSeasonDrivers().stream()
								.filter(sd -> sd.getSeason().getId().equals(sid))
								.map(sd -> sd.getTeam().getShortName())
								.findFirst().orElse("?"));
				driverTeamMap.put(result.getDriver().getId(), teamName);
				guestDriverMap.put(result.getDriver().getId(), lineup.map(RaceLineup::isGuest).orElse(false));
			}
		}

		// Check if lineup graphic can be generated
		var lineups = raceLineupRepository.findByRaceId(race.getId());
		boolean hasLineup = !lineups.isEmpty();
		race.getResults().forEach(result -> driverPsnIds.put(result.getDriver().getId(), result.getDriver().getPsnId()));
		lineups.forEach(row -> driverPsnIds.replace(row.getDriver().getId(), row.shownPsnId()));
		boolean hasHomeCard = false;
		boolean hasAwayCard = false;
		boolean teamsPresent = race.getHomeTeam() != null && race.getAwayTeam() != null;
		if (teamsPresent) {
			var season = race.getMatchday().getSeason();
			hasHomeCard = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), race.getHomeTeam().getId())
					.map(st -> teamCardService.cardExists(st)).orElse(false);
			hasAwayCard = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), race.getAwayTeam().getId())
					.map(st -> teamCardService.cardExists(st)).orElse(false);
		}
		boolean lineupExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/lineup.png"));
		boolean resultsGraphicExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/results.png"));
		boolean provisionalGraphicExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/provisional.png"));
		boolean hasResults = !race.getResults().isEmpty();
        boolean teamOnlyResult = WalkoverScoring.isWalkover(race);

		boolean settingsGraphicExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/settings.png"));
		boolean hasAllSettings = race.hasAllSettings() && race.getCar() != null && race.getTrack() != null;
		boolean lobbySettingsGraphicExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/lobby-settings.png"));
		boolean lobbySettingsReady = race.hasAllSettings() && race.getTrack() != null;

		boolean overlayExists = race.getAttachments().stream()
				.anyMatch(a -> a.getType() == AttachmentType.FILE && a.getUrl().endsWith("/overlay.png"));

		boolean calendarAvailable = raceCalendarService.isCalendarAvailable();
		boolean hasCalendarEvent = race.hasCalendarEvent();
		boolean canCreateCalendarEvent = calendarAvailable
				&& race.getDateTime() != null
				&& race.getHomeTeam() != null
				&& race.getAwayTeam() != null;

		var tieBreakWinner = hasResults && homeTotal == awayTotal ? scoringService.singleLegTieBreakWinner(race) : Optional.<Team>empty();
		boolean homeTieBreakWinner = tieBreakWinner.filter(t -> race.getHomeTeam() != null && t.getId().equals(race.getHomeTeam().getId())).isPresent();
		boolean awayTieBreakWinner = tieBreakWinner.isPresent() && !homeTieBreakWinner;
		return new RaceDetailData(race, homeTotal, awayTotal, driverTeamMap, guestDriverMap,
				hasLineup && hasHomeCard && hasAwayCard,
				!hasLineup, !hasHomeCard || !hasAwayCard, lineupExists,
				(hasResults || teamOnlyResult) && hasHomeCard && hasAwayCard,
				!hasResults && !teamOnlyResult, resultsGraphicExists,
				hasResults && hasHomeCard && hasAwayCard, provisionalGraphicExists,
				hasAllSettings && hasHomeCard && hasAwayCard,
				!hasAllSettings, settingsGraphicExists,
				teamsPresent, overlayExists,
				calendarAvailable, hasCalendarEvent, canCreateCalendarEvent,
				lobbySettingsReady && teamsPresent,
				!lobbySettingsReady, lobbySettingsGraphicExists, RaceCarPresentation.from(race), penaltyTotals,
				homeTieBreakWinner, awayTieBreakWinner, driverPsnIds);
	}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SaveResult saveRace(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
                               UUID trackId, UUID carId, Instant dateTime, Integer numberOfLaps,
                               Integer tyreWearMultiplier, Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
                               String initialFuel, Integer numberOfRequiredPitStops, TimeProgressionMode timeProgressionMode,
                               Integer timeProgressionMultiplier, String weather, String timeOfDay, String availableTyres,
                               String mandatoryTyres, UUID carPoolEntryId, LobbyRulesProfile capturedProfile,
                               RaceStartType startType, RaceSlipstream slipstream) {
        return saveRace(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime, numberOfLaps, tyreWearMultiplier,
                fuelConsumptionMultiplier, refuelingSpeed, initialFuel, numberOfRequiredPitStops, timeProgressionMode,
                timeProgressionMultiplier, weather, timeOfDay, availableTyres, mandatoryTyres, carPoolEntryId, capturedProfile,
                startType, slipstream, null);
    }

    /** {@code loadedHomeTeamId} is the home team the form was opened with; another one now rejects the save. Null skips the check. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SaveResult saveRace(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
                               UUID trackId, UUID carId, Instant dateTime, Integer numberOfLaps,
                               Integer tyreWearMultiplier, Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
                               String initialFuel, Integer numberOfRequiredPitStops, TimeProgressionMode timeProgressionMode,
                               Integer timeProgressionMultiplier, String weather, String timeOfDay, String availableTyres,
                               String mandatoryTyres, UUID carPoolEntryId, LobbyRulesProfile capturedProfile,
                               RaceStartType startType, RaceSlipstream slipstream, UUID loadedHomeTeamId) {
        String error = timeProgressionError(timeProgressionMode, timeProgressionMultiplier);
        if (error != null) return new SaveResult(false, error, id, matchdayId);
        return saveRaceInternal(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime,
                numberOfLaps, tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed, initialFuel,
                numberOfRequiredPitStops, timeProgressionMode, timeProgressionMultiplier, weather, timeOfDay,
                availableTyres, mandatoryTyres, carPoolEntryId, true, capturedProfile, startType, slipstream, loadedHomeTeamId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SaveResult saveRace(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
                               UUID trackId, UUID carId, Instant dateTime,
                               Integer numberOfLaps, Integer tyreWearMultiplier,
                               Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
                               String initialFuel, Integer numberOfRequiredPitStops,
                               TimeProgressionMode timeProgressionMode, Integer timeProgressionMultiplier, String weather,
                               String timeOfDay, String availableTyres, String mandatoryTyres, UUID carPoolEntryId) {
        String error = timeProgressionError(timeProgressionMode, timeProgressionMultiplier);
        if (error != null) return new SaveResult(false, error, id, matchdayId);
        return saveRaceInternal(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime,
                numberOfLaps, tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed,
                initialFuel, numberOfRequiredPitStops, timeProgressionMode, timeProgressionMultiplier,
                weather, timeOfDay, availableTyres, mandatoryTyres, carPoolEntryId, true, LobbyRulesProfile.LEGACY, RaceStartType.GRID_FALSE_START, RaceSlipstream.REAL, null);
    }

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public SaveResult saveRace(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
	                           UUID trackId, UUID carId, Instant dateTime,
	                           Integer numberOfLaps, Integer tyreWearMultiplier,
	                           Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
	                           String initialFuel, Integer numberOfRequiredPitStops,
	                           TimeProgressionMode timeProgressionMode, Integer timeProgressionMultiplier, String weather,
	                           String timeOfDay, String availableTyres, String mandatoryTyres) {
        String error = timeProgressionError(timeProgressionMode, timeProgressionMultiplier);
        if (error != null) return new SaveResult(false, error, id, matchdayId);
        return saveRaceInternal(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime,
                numberOfLaps, tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed,
                initialFuel, numberOfRequiredPitStops, timeProgressionMode,
                timeProgressionMultiplier, weather, timeOfDay, availableTyres, mandatoryTyres, null, false, LobbyRulesProfile.LEGACY, RaceStartType.GRID_FALSE_START, RaceSlipstream.REAL, null);
    }

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public SaveResult saveRace(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
	                           UUID trackId, UUID carId, Instant dateTime,
	                           Integer numberOfLaps, Integer tyreWearMultiplier,
	                           Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
	                           String initialFuel, Integer numberOfRequiredPitStops,
	                           Integer timeProgressionMultiplier, String weather,
	                           String timeOfDay, String availableTyres, String mandatoryTyres) {
        if (timeProgressionMultiplier != null && timeProgressionMultiplier < 0) {
            return new SaveResult(false, "Time multiplier must be a nonnegative integer.", id, matchdayId);
        }
        // Legacy callers explicitly retain numeric draft semantics, including an incomplete null.
        return saveRaceInternal(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime,
                numberOfLaps, tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed,
                initialFuel, numberOfRequiredPitStops, TimeProgressionMode.MULTIPLIER,
                timeProgressionMultiplier, weather, timeOfDay, availableTyres, mandatoryTyres, null, false, LobbyRulesProfile.LEGACY, RaceStartType.GRID_FALSE_START, RaceSlipstream.REAL, null);
    }

	private SaveResult saveRaceInternal(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
	                           UUID trackId, UUID carId, Instant dateTime,
	                           Integer numberOfLaps, Integer tyreWearMultiplier,
	                           Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
	                           String initialFuel, Integer numberOfRequiredPitStops,
	                           TimeProgressionMode timeProgressionMode, Integer timeProgressionMultiplier, String weather,
	                           String timeOfDay, String availableTyres, String mandatoryTyres, UUID carPoolEntryId, boolean nativeSelection,
                               LobbyRulesProfile capturedProfile, RaceStartType startType, RaceSlipstream slipstream, UUID loadedHomeTeamId) {
        try {
            var matchday = matchdayRepository.findById(matchdayId).orElseThrow();
            Race race = id != null ? raceRepository.findById(id).orElseThrow() : new Race();
            var lockedSeason = lockSelectionContext(race, matchday);
            LobbyRulesPolicy.requireCurrent(lockedSeason, capturedProfile, startType, slipstream);
            if (id != null) race = raceRepository.findByIdForSelectionUpdate(id).orElseThrow();
            if (loadedHomeTeamId != null && race.getHomeTeam() != null && !loadedHomeTeamId.equals(race.getHomeTeam().getId())) {
                return new SaveResult(false, "Nothing was saved, because the sides have changed since this form was opened. "
                        + race.getHomeTeam().getShortName() + " is at home now. Reload the page and enter your changes again", id, matchdayId);
            }
            var homeTeam = teamRepository.findById(homeTeamId).orElseThrow();
            var awayTeam = awayTeamId != null ? teamRepository.findById(awayTeamId).orElseThrow() : null;
            boolean bye = race.isBye() || race.getPlayoffMatchup() != null && race.getPlayoffMatchup().isBye();
            if (!bye && awayTeam == null) return new SaveResult(false, "Choose an away team.", id, matchdayId);
            boolean samePairing = sameTeam(race.getHomeTeam(), homeTeam) && sameTeam(race.getAwayTeam(), awayTeam);
            if (homeTeamId.equals(awayTeamId) && !samePairing) {
                return new SaveResult(false, "A team cannot play against itself", id, matchdayId);
            }
            if (!nativeSelection && (race.getCarPoolEntry() != null
                    || lockedSeason.getCarPoolMode() == CarPoolMode.CATEGORY_POOL && carId != null)) {
                return new SaveResult(false, "Choose a category pool entry together with its frozen member car.", id, matchdayId);
            }
            var track = trackId != null ? trackRepository.findById(trackId).orElse(null) : null;
            var car = carId != null ? carRepository.findById(carId).orElse(null) : null;
            if (carId != null && car == null) return new SaveResult(false, "Choose an existing car.", id, matchdayId);
            if (trackId != null && track == null) return new SaveResult(false, "Choose an existing track.", id, matchdayId);
            var rejection = validatePairingChange(race, matchday, homeTeam, awayTeam);
            if (rejection == null) rejection = validateUniquePairing(race, matchday, homeTeam, awayTeam);
            boolean pairingKept = samePairing && race.getMatchday() != null && race.getMatchday().getId().equals(matchdayId);
            if (rejection == null && !hasTeams(race, homeTeam, awayTeam) && !(id == null && hasMatch(matchday, homeTeam, awayTeam)))
                rejection = matchGroups.pairingRejection(lockedSeason, homeTeam, awayTeam);
            if (rejection == null && race.getPlayoffMatchup() == null && !pairingKept) {
                rejection = matchGroups.rejection(matchday, homeTeam, awayTeam);
            }
            final Race editedRace = race;
            var planned = plannedPairing(race, homeTeam, awayTeam, track);
            if (rejection == null) {
                var assignments = planned.stream().map(plan -> new RaceCarSelectionService.Assignment(
                        plan.race().getId(), plan.home().getId(), bye,
                        plan.race() == editedRace ? carPoolEntryId : entryId(plan.race()),
                        plan.race() == editedRace ? carId : carId(plan.race()))).toList();
                rejection = carSelections.validateAssignments(lockedSeason.getId(), assignments).message();
            }
            for (var plan : planned) {
                if (rejection == null) rejection = pickGuard.identityRejection(plan.race(), matchdayId, plan.home(), plan.away());
                if (rejection == null) rejection = incidentGuard.identityRejection(plan.race(), matchdayId, plan.home(), plan.away());
                if (rejection == null) rejection = penaltyGuard.identityRejection(plan.race(), matchdayId, plan.home(), plan.away());
                if (rejection == null) rejection = disqualificationGuard.identityRejection(plan.race(), matchdayId, plan.home(), plan.away());
            }
            if (rejection != null) return new SaveResult(false, rejection, id, matchdayId);
            var tyreInputs = NativeTyreInputs.resolve(race, carPoolEntryId, carId, lockedSeason.getLobbyRulesProfile(), availableTyres, mandatoryTyres);
            var submittedSettings = new RaceSettingsValues(numberOfLaps, tyreWearMultiplier, fuelConsumptionMultiplier,
                    refuelingSpeed, initialFuel, numberOfRequiredPitStops, timeProgressionMode, timeProgressionMultiplier,
                    weather, timeOfDay, tyreInputs.available(), tyreInputs.mandatory(), startType, slipstream);
            rejection = trackSelections.rejection(lockedSeason, planned.stream()
                    .map(plan -> new RaceTrackSelectionService.Assignment(plan.race().getId(), plan.home(), plan.track())).toList());
            if (rejection != null) return new SaveResult(false, rejection, id, matchdayId);
            var selectedEntry = carPoolEntryId == null ? null : lockedSeason.getCarPoolEntries().stream()
                    .filter(entry -> carPoolEntryId.equals(entry.getId())).findFirst().orElseThrow();
            RaceTyrePolicy.require(lockedSeason, selectedEntry, car, submittedSettings);

            race.setMatchday(matchday);
            if (race.getPlayoffMatchup() == null) {
                applyPairing(race, matchday, homeTeam, awayTeam);
            }

            boolean dateTimeChanged = id != null && !Objects.equals(race.getDateTime(), dateTime);
            race.setDateTime(dateTime);

            settingsApplication.apply(race, track, car, selectedEntry, submittedSettings);

            raceRepository.save(race);
            if (dateTimeChanged && race.getMatch() != null) {
                eventPublisher.publishEvent(new MatchScheduleFieldsChangedEvent(race.getMatch().getId()));
            }
            log.info("Saved race: {} vs {} ({})", homeTeam.getShortName(), awayTeam != null ? awayTeam.getShortName() : "bye", matchday.getLabel());
            return new SaveResult(true,
                    "Race saved: " + homeTeam.getShortName() + " vs " + (awayTeam != null ? awayTeam.getShortName() : "bye")
                            + openSetup(race),
                    race.getId(), matchdayId);
        } catch (RuntimeException ex) {
            throw RaceSelectionConcurrency.translate(ex);
        }
    }

    /** Names what is still open once a setup was started, because setup graphics and the trailer wait for all of it. */
    private static String openSetup(Race race) {
        if (race.getTrack() == null && race.getCar() == null) return "";
        var missing = race.missingSetup();
        return missing.isEmpty() ? "" : ". Still empty: " + String.join(", ", missing);
    }

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String saveResults(UUID raceId, List<RaceResultData> results) {
		return saveResults(raceId, results, null);
	}

	/**
	 * {@code manager} signs a new or cleared DSQ in its permanent history. An outer transaction must be READ_COMMITTED,
	 * because the organisation check must see results committed while this write waited for the season lock.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String saveResults(UUID raceId, List<RaceResultData> results, String manager) {
        scoreLocks.lockRace(raceId);
		var race = raceRepository.findById(raceId).orElseThrow();
		requireBothTeams(race);
		PlayoffDecisionGuard.requireOpen(race);
		if (race.getMatchday().getPhase().getRaceScoring() == null && results.stream().anyMatch(r -> r.driverId() != null)) {
			throw new BusinessRuleException(NO_RACE_SCORING);
		}

        var supplied = results.stream().filter(r -> r.driverId() != null).toList();
        var driverIds = new java.util.HashSet<UUID>();
        var positions = new java.util.HashSet<Integer>();
        var qualiPositions = new java.util.HashSet<Integer>();
        for (var row : supplied) {
            if (!driverIds.add(row.driverId())) throw new BusinessRuleException("A driver may appear only once in a race");
            if (row.outcome() == RaceOutcome.DNS) continue;
            if (row.position() < 1 || row.position() > 12 || row.qualiPosition() < 1 || row.qualiPosition() > 12)
                throw new BusinessRuleException("Result positions must be between 1 and 12");
            if (!positions.add(row.position())) throw new BusinessRuleException("Results require unique finishing positions");
            if (!qualiPositions.add(row.qualiPosition())) throw new BusinessRuleException("Results require unique qualifying positions");
        }
        if (supplied.stream().filter(row -> row.outcome() != RaceOutcome.DNS && row.fastestLap()).count() > 1)
            throw new BusinessRuleException("Only one driver can hold the fastest lap");
        disqualificationGuard.requireRetainedDrivers(race, driverIds);
        var existing = race.getResults().stream().collect(java.util.stream.Collectors.toMap(r -> r.getDriver().getId(), r -> r));
        // Resolve every incoming driver before mutating the retained result collection.
        var drivers = supplied.stream().collect(java.util.stream.Collectors.toMap(RaceResultData::driverId,
                rd -> driverRepository.findById(rd.driverId()).orElseThrow()));
        organisations.requireInAdmin(race, newStarts(race, supplied, existing, drivers));
        race.getResults().removeIf(r -> !driverIds.contains(r.getDriver().getId()));
        var changes = new ArrayList<RaceDisqualificationService.Change>();
        for (var rd : supplied) {
            var result = existing.get(rd.driverId());
            if (result == null) {
                result = new RaceResult(race, drivers.get(rd.driverId()), 0, 0, false);
                race.getResults().add(result);
            }
            apply(rd, result).ifPresent(changes::add);
        }
        var completedLineup = storeSuccessorStarts(race);
        scoringService.calculatePoints(race.getResults(), race.getMatchday().getPhase().getRaceScoring());
        if (!changes.isEmpty()) {
            raceRepository.saveAndFlush(race);
            disqualifications.record(race, changes, manager);
        }

        // Flush retained rows and orphan removals before querying all legs for their totals.
		raceRepository.saveAndFlush(race);
		if (race.getResults().isEmpty()) {
			scoringService.recomputeMatchScoresFromAllLegs(race);
		} else {
			scoringService.aggregateMatchScores(race);
		}
		eventPublisher.publishEvent(new RaceResultsSavedEvent(race.getId()));

        int homeScore = 0, awayScore = 0;
        if (!race.getResults().isEmpty()) {
            var totals = scoringService.calculateRaceTotals(race, race.getHomeTeam().getId());
            homeScore = totals.home().official(); awayScore = totals.away().official();
        }

		log.info("Saved results for {} vs {}: {} : {}",
				race.getHomeTeam().getShortName(), race.getAwayTeam().getShortName(), homeScore, awayScore);
		return "Results saved: " + race.getHomeTeam().getShortName() + " " + homeScore +
				" : " + awayScore + " " + race.getAwayTeam().getShortName()
				+ (completedLineup.isEmpty() ? "" : ". The lineup now lists " + String.join(", ", completedLineup)
				+ ". Remove a driver there if he did not race");
	}

	/** The regular starts that had no result or a DNS until now. A driver without a row or a registration has no team. */
	private List<DriverOrganisationRule.Start> newStarts(Race race, List<RaceResultData> supplied, Map<UUID, RaceResult> existing,
	                                                     Map<UUID, Driver> drivers) {
		var scored = supplied.stream().filter(row -> row.outcome() != RaceOutcome.DNS).map(RaceResultData::driverId)
				.filter(driverId -> !existing.containsKey(driverId) || !existing.get(driverId).getOutcome().isPlaced()).toList();
		if (scored.isEmpty()) return List.of();
		var rows = raceLineupRepository.findByRaceId(race.getId()).stream()
				.collect(Collectors.toMap(row -> row.getDriver().getId(), row -> row));
		var registered = registeredTeams(race);
		var starts = new ArrayList<DriverOrganisationRule.Start>();
		for (var driverId : scored) {
			var row = rows.get(driverId);
			var team = row == null ? registered.get(driverId) : row.isGuest() ? null : row.getTeam();
			if (team != null) starts.add(new DriverOrganisationRule.Start(drivers.get(driverId), null, team));
		}
		return starts;
	}

	private Map<UUID, Team> registeredTeams(Race race) {
		return seasonDriverRepository.findBySeasonId(race.getMatchday().getSeason().getId()).stream()
				.collect(Collectors.toMap(row -> row.getDriver().getId(), SeasonDriver::getTeam));
	}

	/**
	 * A driver of a team that replaced one side would count for the opponent without a lineup row. With one such driver, every result
	 * without a row gets one, because readers take the rows of a race as complete. Returns the PSN IDs of the drivers with a new row.
	 */
	private List<String> storeSuccessorStarts(Race race) {
		if (Stream.of(race.getHomeTeam(), race.getAwayTeam()).allMatch(side -> LineupTargetRules.successorTeams(race, side).isEmpty())) return List.of();
		var fielded = raceLineupRepository.findByRaceId(race.getId()).stream().map(row -> row.getDriver().getId()).toList();
		var registered = registeredTeams(race);
		var missing = race.getResults().stream().map(RaceResult::getDriver)
				.filter(driver -> !fielded.contains(driver.getId()) && registered.containsKey(driver.getId())).toList();
		if (missing.stream().allMatch(driver -> LineupTargetRules.competes(race, registered.get(driver.getId())))) return List.of();
		var added = new ArrayList<String>();
		for (var driver : missing) {
			LineupTargetRules.fieldedAs(race, registered.get(driver.getId())).ifPresent(team -> {
				raceLineupRepository.save(new RaceLineup(race, driver, team));
				added.add(driver.getPsnId());
			});
		}
		return added;
	}

	/** Applies everything but a changed DSQ, which needs its history and is returned. */
	private static Optional<RaceDisqualificationService.Change> apply(RaceResultData row, RaceResult result) {
		boolean dns = row.outcome() == RaceOutcome.DNS;
		if (dns && result.isDisqualified()) {
			throw new BusinessRuleException("Clear the DSQ of " + row.driverPsnId() + " before marking a DNS");
		}
		result.setPosition(dns ? 0 : row.position());
		result.setQualiPosition(dns ? 0 : row.qualiPosition());
		result.setFastestLap(!dns && row.fastestLap());
		if (row.outcome() == null) {
			if (result.getOutcome() == RaceOutcome.DNS) result.setOutcome(RaceOutcome.FINISHED);
			return Optional.empty();
		}
		boolean dsq = row.outcome() == RaceOutcome.DSQ;
		if (!dsq) {
			result.setOutcome(row.outcome());
			result.setDnfWithoutPoints(row.outcome() == RaceOutcome.DNF && !row.racePoints());
		} else if (result.getOutcome() == RaceOutcome.DNS) {
			result.setOutcome(RaceOutcome.FINISHED);
		}
		boolean keepsPoints = dsq && row.racePoints();
		return dsq == result.isDisqualified() && keepsPoints == result.isDsqKeepsPoints() ? Optional.empty()
				: Optional.of(new RaceDisqualificationService.Change(row.driverId(), dsq, keepsPoints, row.reason()));
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String quickScore(UUID raceId, int homeScore, int awayScore) {
		return quickScore(raceId, homeScore, awayScore, null);
	}

	/**
	 * Scores and {@code expectedHome} follow the sides of the match, also for a reversed race. {@code expectedHome} is the
	 * team that the form labelled as home; another one now rejects the score. Null skips the check.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String quickScore(UUID raceId, int homeScore, int awayScore, UUID expectedHome) {
        scoreLocks.lockRace(raceId);
		var race = raceRepository.findById(raceId).orElseThrow();
		if (race.getMatch() != null && race.getMatch().getWalkoverTeam() != null) {
			throw new BusinessRuleException("A walkover match has no score");
		}
		if (race.getMatch() == null || race.getPlayoffMatchup() != null) {
			throw new BusinessRuleException("A playoff race has no quick score. Enter its driver results");
		}
		requireBothTeams(race);
		var match = race.getMatch();
		if (expectedHome != null) HomeSide.requireUnchanged(match.getHomeTeam(), expectedHome);
		if (homeScore < 0 || awayScore < 0) {
			throw new BusinessRuleException("Scores must be zero or more");
		}
		var legs = raceRepository.findByMatchId(race.getMatch().getId());
        if (legs.stream().anyMatch(penaltyGuard::protects) || legs.stream().anyMatch(disqualificationGuard::protects)) {
            throw new BusinessRuleException("Quick scores cannot replace a match with penalty or DSQ history; enter or correct each race's driver results");
        }
		if (legs.stream().anyMatch(leg -> !leg.getResults().isEmpty())) {
			throw new BusinessRuleException("This match has driver results. Correct them instead of entering a quick score");
		}
		if (homeScore == awayScore && race.getMatch().getMatchday().getPhase().isTieBreakRaceWinner()) {
			throw new BusinessRuleException("Enter driver results for at least one race to break the tie");
		}
		match.setHomeScore(homeScore);
		match.setAwayScore(awayScore);
		raceRepository.save(race);
		scoringService.aggregateMatchScores(race);
		log.info("Quick score: {} {} : {} {}",
				match.getHomeTeam().getShortName(), homeScore, awayScore, match.getAwayTeam().getShortName());
		return match.getHomeTeam().getShortName() + " " + homeScore + " : " + awayScore + " " + match.getAwayTeam().getShortName();
	}

	private static void requireBothTeams(Race race) {
		if (race.getMatch() != null && race.getMatch().isBye()) {
			throw new BusinessRuleException("A bye has no score");
		}
		if (race.getHomeTeam() == null || race.getAwayTeam() == null) {
			throw new BusinessRuleException("Set both teams before entering a score");
		}
	}

	@Transactional(isolation = Isolation.READ_COMMITTED)
	public UUID deleteRace(UUID raceId) {
		var race = raceRepository.findById(raceId).orElseThrow();
        lockSelectionContext(race, race.getMatchday());
        race = raceRepository.findByIdForSelectionUpdate(raceId).orElseThrow();
        pickGuard.requireNoHistory(List.of(race));
        incidentGuard.requireNoHistory(List.of(race));
        penaltyGuard.requireNoHistory(List.of(race));
        disqualificationGuard.requireNoHistory(List.of(race));
		PlayoffDecisionGuard.requireOpen(race);
		var matchdayId = race.getMatchday().getId();
		var match = race.getMatch();
		var matchup = race.getPlayoffMatchup();
		boolean hadResults = !race.getResults().isEmpty();
		log.info("Deleting race: {} vs {}", race.getHomeTeam().getShortName(),
                race.getAwayTeam() != null ? race.getAwayTeam().getShortName() : "bye");
		raceLineupRepository.deleteAll(raceLineupRepository.findByRaceId(raceId));
		if (match != null) {
			match.getRaces().remove(race);
		}
		if (matchup != null) {
			matchup.getRaces().remove(race);
		}
		raceRepository.delete(race);
		raceRepository.flush();
		PlayoffRaceNames.renameAfterDeletion(List.of(race), raceRepository, matchdayRepository);
		if (hadResults && match != null) {
			scoringService.recomputeMatchScores(match);
		}
		if (hadResults && matchup != null) {
			scoringService.recomputePlayoffMatchupScores(matchup);
		}
		return matchdayId;
	}

	/**
	 * Rejects a change of the race's effective teams or phase for playoff races, and a change of
	 * teams, matchday or phase once the pairing has results, a walkover or a score; changes nothing.
	 */
	private String validatePairingChange(Race race, Matchday matchday, Team homeTeam, Team awayTeam) {
		if (race.getId() == null) {
			return null;
		}
		boolean teamsChanged = !sameTeam(race.getHomeTeam(), homeTeam) || !sameTeam(race.getAwayTeam(), awayTeam);
		boolean phaseChanged = !race.getMatchday().getPhase().getId().equals(matchday.getPhase().getId());
		boolean matchdayChanged = !race.getMatchday().getId().equals(matchday.getId());
		if (!teamsChanged && !phaseChanged && !matchdayChanged) {
			return null;
		}
		if (race.getPlayoffMatchup() != null && (teamsChanged || phaseChanged)) {
			return "The teams and phase of a playoff race come from its playoff matchup";
		}
		var legs = race.getMatch() != null ? raceRepository.findByMatchId(race.getMatch().getId()) : List.of(race);
		if (legs.stream().anyMatch(leg -> !leg.getResults().isEmpty())) {
			return "Teams, matchday and phase cannot change after results were entered";
		}
		Match match = race.getMatch();
		if (match != null && match.getWalkoverTeam() != null) {
			return "Teams, matchday and phase cannot change while a walkover is recorded. Clear the walkover first";
		}
		if (match != null && (match.getHomeScore() != null || match.getAwayScore() != null)) {
			return "Teams, matchday and phase cannot change after a score was recorded. "
					+ "Use Clear score on the match edit page first";
		}
		return null;
	}

	/**
	 * Rejects moving a race's match onto a pairing that another match of its matchday already holds,
	 * in either orientation; changes nothing. A new race joins such a match instead.
	 */
	private String validateUniquePairing(Race race, Matchday matchday, Team homeTeam, Team awayTeam) {
		Match own = race.getMatch();
		if (race.getPlayoffMatchup() != null || own == null || awayTeam == null) {
			return null;
		}
		for (Team[] pair : new Team[][] {{homeTeam, awayTeam}, {awayTeam, homeTeam}}) {
			var other = matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(),
					pair[0].getId(), pair[1].getId());
			if (other.isPresent() && !other.get().getId().equals(own.getId())) {
				return "Match already exists: " + pair[0].getShortName() + " vs " + pair[1].getShortName();
			}
		}
		return null;
	}

	/**
	 * Maps the submitted effective teams onto the shared Match through this leg's orientation and
	 * keeps every reversed leg of the match reversed.
	 */
	private void applyPairing(Race race, Matchday matchday, Team homeTeam, Team awayTeam) {
		Match match = race.getMatch();
		if (match == null) {
			joinOrCreateMatch(race, matchday, homeTeam, awayTeam);
			return;
		}
        match.setMatchday(matchday);
        for (var leg : raceRepository.findByMatchId(match.getId())) leg.setMatchday(matchday);
		if (sameTeam(race.getHomeTeam(), homeTeam) && sameTeam(race.getAwayTeam(), awayTeam)) {
			return;
		}
		boolean reversedLeg = race.hasTeamOverrides();
		match.setHomeTeam(reversedLeg ? awayTeam : homeTeam);
		match.setAwayTeam(reversedLeg ? homeTeam : awayTeam);
		for (var leg : raceRepository.findByMatchId(match.getId())) {
			if (leg.hasTeamOverrides()) {
				leg.setHomeTeamOverride(match.getAwayTeam());
				leg.setAwayTeamOverride(match.getHomeTeam());
			}
		}
	}

	/** A new race becomes a further leg of the matchday's match of the two teams, reversed when the teams are. */
	private void joinOrCreateMatch(Race race, Matchday matchday, Team homeTeam, Team awayTeam) {
		var same = matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(),
				homeTeam.getId(), awayTeam.getId());
		if (same.isPresent()) {
			race.setMatch(same.get());
			return;
		}
		var reversed = matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(),
				awayTeam.getId(), homeTeam.getId());
		if (reversed.isPresent()) {
			race.setMatch(reversed.get());
			race.setHomeTeamOverride(homeTeam);
			race.setAwayTeamOverride(awayTeam);
			return;
		}
		race.setMatch(matchRepository.save(new Match(matchday, homeTeam, awayTeam)));
	}

	private boolean hasMatch(Matchday matchday, Team one, Team other) {
		return matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(), one.getId(), other.getId())
				.or(() -> matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(), other.getId(), one.getId())).isPresent();
	}

	/** Whether the race already names these teams, on either side. */
	private static boolean hasTeams(Race race, Team one, Team other) {
		return ids(race.getHomeTeam(), race.getAwayTeam()).equals(ids(one, other));
	}

	private static Set<UUID> ids(Team one, Team other) {
		return Stream.of(one, other).filter(Objects::nonNull).map(Team::getId).collect(Collectors.toSet());
	}

	private static boolean sameTeam(Team a, Team b) {
		return a != null && b != null && a.getId().equals(b.getId());
	}

    private static String timeProgressionError(TimeProgressionMode mode, Integer multiplier) {
        if (mode == null) return "Choose a time progression mode.";
        if (mode == TimeProgressionMode.EQUAL_CONDITIONS && multiplier != null) {
            return "Equal Conditions requires an empty time multiplier.";
        }
        return multiplier != null && multiplier < 0 ? "Time multiplier must be a nonnegative integer." : null;
    }

    private Season lockSelectionContext(Race race, Matchday target) {
        UUID targetId = target.getSeason().getId();
        UUID sourceId = race.getId() == null ? targetId : race.getMatchday().getSeason().getId();
        var seasonIds = new TreeSet<UUID>(List.of(sourceId, targetId));
        Season selected = null;
        for (var seasonId : seasonIds) {
            var season = seasonRepository.findByIdForUpdate(seasonId).orElseThrow();
            if (seasonId.equals(targetId)) selected = season;
        }
        for (var seasonId : seasonIds) raceRepository.findBySeasonForSelectionUpdate(seasonId);
        if (race.getId() != null) {
            var current = raceRepository.findByIdForSelectionUpdate(race.getId()).orElseThrow();
            if (!sourceId.equals(current.getMatchday().getSeason().getId())) {
                throw new BusinessRuleException("The race moved while saving. Reload it and try again.");
            }
        }
        return selected;
    }

    private List<PlannedRace> plannedPairing(Race edited, Team home, Team away, Track track) {
        var legs = edited.getMatch() != null && edited.getId() != null
                ? new ArrayList<>(raceRepository.findByMatchId(edited.getMatch().getId())) : new ArrayList<Race>();
        if (legs.stream().noneMatch(leg -> leg == edited || Objects.equals(leg.getId(), edited.getId()))) legs.add(edited);
        Team regularHome = edited.hasTeamOverrides() ? away : home;
        Team regularAway = edited.hasTeamOverrides() ? home : away;
        return legs.stream().map(leg -> new PlannedRace(leg,
                leg == edited ? home : leg.hasTeamOverrides() ? regularAway : regularHome,
                leg == edited ? away : leg.hasTeamOverrides() ? regularHome : regularAway,
                leg == edited ? track : leg.getTrack())).toList();
    }

    private static UUID entryId(Race race) { return race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(); }
    private static UUID carId(Race race) { return race.getCar() == null ? null : race.getCar().getId(); }
    private record PlannedRace(Race race, Team home, Team away, Track track) {}

	public record RaceData(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
	                       UUID trackId, UUID carId, Instant dateTime,
	                       List<RaceResultData> results,
	                       Integer numberOfLaps, Integer tyreWearMultiplier,
	                       Integer fuelConsumptionMultiplier, Integer refuelingSpeed,
	                       String initialFuel, Integer numberOfRequiredPitStops,
	                       Integer timeProgressionMultiplier, String weather,
	                       String timeOfDay, String availableTyres, String mandatoryTyres,
                           TimeProgressionMode timeProgressionMode, UUID carPoolEntryId,
                           LobbyRulesProfile lobbyRulesProfile, RaceStartType startType, RaceSlipstream slipstream) {
        public RaceData(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
                        UUID trackId, UUID carId, Instant dateTime, List<RaceResultData> results,
                        Integer numberOfLaps, Integer tyreWearMultiplier, Integer fuelConsumptionMultiplier,
                        Integer refuelingSpeed, String initialFuel, Integer numberOfRequiredPitStops,
                        Integer timeProgressionMultiplier, String weather, String timeOfDay, String availableTyres,
                        String mandatoryTyres, TimeProgressionMode timeProgressionMode, UUID carPoolEntryId) {
            this(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime, results, numberOfLaps,
                    tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed, initialFuel, numberOfRequiredPitStops,
                    timeProgressionMultiplier, weather, timeOfDay, availableTyres, mandatoryTyres, timeProgressionMode, carPoolEntryId,
                    LobbyRulesProfile.LEGACY, RaceStartType.GRID_FALSE_START, RaceSlipstream.REAL);
        }
        public RaceData(UUID id, UUID matchdayId, UUID homeTeamId, UUID awayTeamId,
                        UUID trackId, UUID carId, Instant dateTime, List<RaceResultData> results,
                        Integer numberOfLaps, Integer tyreWearMultiplier, Integer fuelConsumptionMultiplier,
                        Integer refuelingSpeed, String initialFuel, Integer numberOfRequiredPitStops,
                        Integer timeProgressionMultiplier, String weather, String timeOfDay,
                        String availableTyres, String mandatoryTyres, TimeProgressionMode timeProgressionMode) {
            this(id, matchdayId, homeTeamId, awayTeamId, trackId, carId, dateTime, results, numberOfLaps,
                    tyreWearMultiplier, fuelConsumptionMultiplier, refuelingSpeed, initialFuel, numberOfRequiredPitStops,
                    timeProgressionMultiplier, weather, timeOfDay, availableTyres, mandatoryTyres, timeProgressionMode, null);
        }
    }

	public record RaceResultData(UUID driverId, String driverPsnId, String teamShortName,
	                             int position, int qualiPosition, boolean fastestLap,
	                             RaceOutcome outcome, boolean racePoints, String reason) {

		/** Leaves the outcome of a saved result as it is. */
		public RaceResultData(UUID driverId, String driverPsnId, String teamShortName, int position, int qualiPosition, boolean fastestLap) {
			this(driverId, driverPsnId, teamShortName, position, qualiPosition, fastestLap, null, false, null);
		}
	}

	public record RaceListData(List<Race> races, Map<UUID, int[]> raceScores,
	                           Matchday matchday, UUID selectedSeasonId, List<Season> seasons,
                               Map<UUID, RaceCarPresentation> carPresentations) {
	}

	public record RaceDetailData(Race race, int homeTotal, int awayTotal,
	                             Map<UUID, String> driverTeamMap, Map<UUID, Boolean> guestDriverMap,
	                             boolean canGenerateLineup,
	                             boolean lineupMissing, boolean cardsMissing, boolean lineupExists,
	                             boolean canGenerateResults, boolean resultsMissing, boolean resultsExist,
	                             boolean canGenerateProvisional, boolean provisionalExists,
	                             boolean canGenerateSettings, boolean settingsMissing, boolean settingsExist,
	                             boolean canGenerateOverlay, boolean overlayExists,
	                             boolean calendarAvailable, boolean hasCalendarEvent,
	                             boolean canCreateCalendarEvent,
	                             boolean canGenerateLobbySettings, boolean lobbySettingsMissing,
	                             boolean lobbySettingsExist, RaceCarPresentation carPresentation, RacePenaltyTotals penaltyTotals,
	                             boolean homeTieBreakWinner, boolean awayTieBreakWinner, Map<UUID, String> driverPsnIds) {

		public RaceDetailData(Race race, int homeTotal, int awayTotal,
		                      Map<UUID, String> driverTeamMap, Map<UUID, Boolean> guestDriverMap,
		                      boolean canGenerateLineup,
		                      boolean lineupMissing, boolean cardsMissing, boolean lineupExists,
		                      boolean canGenerateResults, boolean resultsMissing, boolean resultsExist,
		                      boolean canGenerateProvisional, boolean provisionalExists,
		                      boolean canGenerateSettings, boolean settingsMissing, boolean settingsExist,
		                      boolean canGenerateOverlay, boolean overlayExists,
		                      boolean calendarAvailable, boolean hasCalendarEvent,
		                      boolean canCreateCalendarEvent,
		                      boolean canGenerateLobbySettings, boolean lobbySettingsMissing,
		                      boolean lobbySettingsExist, RaceCarPresentation carPresentation, RacePenaltyTotals penaltyTotals) {
			this(race, homeTotal, awayTotal, driverTeamMap, guestDriverMap, canGenerateLineup, lineupMissing, cardsMissing,
					lineupExists, canGenerateResults, resultsMissing, resultsExist, canGenerateProvisional, provisionalExists,
					canGenerateSettings, settingsMissing, settingsExist, canGenerateOverlay, overlayExists, calendarAvailable,
					hasCalendarEvent, canCreateCalendarEvent, canGenerateLobbySettings, lobbySettingsMissing, lobbySettingsExist,
					carPresentation, penaltyTotals, false, false, Map.of());
		}
	}

	public record ResultsFormData(RaceData data, Race race, RaceScoring raceScoring, RaceCarPresentation carPresentation,
	                              boolean lineupMissing, List<RaceResultData> driversWithoutResult) {
		/** Names only drivers among the listed rows, because a rejected form can be older than the lineup. */
		public List<String> namesWithoutResult(java.util.Collection<UUID> listed) {
			return driversWithoutResult.stream().filter(row -> listed.contains(row.driverId())).map(RaceResultData::driverPsnId).toList();
		}

	    public Map<UUID, ResultStatus> resultStatuses() {
            return race.getResults().stream().collect(java.util.stream.Collectors.toMap(r -> r.getDriver().getId(),
                    r -> new ResultStatus(r.getId(), r.isDisqualified(), r.getClassificationLabel(), r.isDsqKeepsPoints())));
        }
	}

    public record ResultStatus(UUID resultId, boolean disqualified, String classificationLabel, boolean keepsPoints) {}

	public record RaceFormData(RaceData data, List<Matchday> matchdays, List<MatchGroupService.TeamChoice> teams,
	                           List<Car> seasonCars, List<Track> seasonTracks,
	                           Set<UUID> usedCarIds, Set<UUID> usedTrackIds,
	                           Car outOfPoolCar, Track outOfPoolTrack, CarSelectionForm carSelection,
                               RaceFormDataService.TrackChoice unavailableTrack) {
        public RaceFormData(RaceData data, List<Matchday> matchdays, List<MatchGroupService.TeamChoice> teams, List<Car> seasonCars,
                            List<Track> seasonTracks, Set<UUID> usedCarIds, Set<UUID> usedTrackIds,
                            Car outOfPoolCar, Track outOfPoolTrack) {
            this(data, matchdays, teams, seasonCars, seasonTracks, usedCarIds, usedTrackIds,
                    outOfPoolCar, outOfPoolTrack, CarSelectionForm.empty(), null);
        }

        public RaceDistanceUnit distanceUnit(UUID matchdayId) {
            return matchdays.stream().filter(matchday -> matchday.getId().equals(matchdayId)).findFirst()
                    .map(matchday -> matchday.getSeason().getRaceDistanceUnit()).orElse(RaceDistanceUnit.LAPS);
        }
    }

    public record CarSelectionForm(boolean category, boolean frozen, List<RaceCarSelectionService.EntryChoice> entries,
                                   List<RaceCarSelectionService.CarChoice> cars,
                                   RaceCarSelectionService.CarChoice unavailableEntry,
                                   RaceCarSelectionService.CarChoice unavailableCar, String hint, boolean consumed) {
        public static CarSelectionForm empty() {
            return new CarSelectionForm(false, false, List.of(), List.of(), null, null,
                    "Choose from this season's catalog.", false);
        }
    }

	public record SaveResult(boolean success, String message, UUID raceId, UUID matchdayId) {
	}
}
