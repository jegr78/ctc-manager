package org.ctc.domain.service;

import java.util.*;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only service for assembling race form data.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RaceFormDataService {

    private final RaceRepository raceRepository;
    private final MatchdayRepository matchdayRepository;
    private final TeamRepository teamRepository;
    private final CarRepository carRepository;
    private final TrackRepository trackRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final RaceCarSelectionService carSelections;
    private final PickReservationService reservations;
    private final SeasonRepository seasonRepository;
    private final MatchGroupService matchGroups;

    public RaceService.RaceFormData getSubmittedRaceFormData(UUID matchdayId, UUID homeTeamId, UUID raceId,
                                                           UUID entryId, UUID carId, UUID trackId) {
        var season = matchdayId == null ? null : matchdayRepository.findById(matchdayId).map(Matchday::getSeason).orElse(null);
        var data = new RaceService.RaceData(raceId, matchdayId, homeTeamId, null, trackId, carId, null,
                List.of(), null, null, null, null, null, null, null, null, null, null, null,
                TimeProgressionMode.MULTIPLIER, entryId, season == null ? LobbyRulesProfile.LEGACY : season.getLobbyRulesProfile(),
                RaceStartType.GRID_FALSE_START, RaceSlipstream.REAL);
        return assemble(data, season);
    }

    public RaceService.RaceFormData getNewRaceFormData(UUID matchdayId) {
        return getSubmittedRaceFormData(matchdayId, null, null, null, null, null);
    }

    public RaceService.RaceFormData getRaceFormData(UUID raceId) {
        var race = raceRepository.findById(raceId).orElseThrow();
        return assemble(toRaceData(race), race.getMatchday().getSeason());
    }

    private RaceService.RaceFormData assemble(RaceService.RaceData data, Season season) {
        if (season == null) {
            return new RaceService.RaceFormData(data, matchdayRepository.findAll(), List.of(),
                    List.of(), List.of(), Set.of(), Set.of(), null, null);
        }
        var teams = teamChoices(data);
        UUID knownHome = data.homeTeamId() != null && teamRepository.existsById(data.homeTeamId()) ? data.homeTeamId() : null;
        var available = carSelections.availability(season.getId(), knownHome, data.id());
        boolean category = available.poolMode() == CarPoolMode.CATEGORY_POOL;
        var selected = available.entries().stream().filter(entry -> entry.id().equals(data.carPoolEntryId())).findFirst().orElse(null);
        var memberCars = selected == null ? List.<RaceCarSelectionService.CarChoice>of() : selected.cars();
        var selectedCar = data.carId() == null ? null : carRepository.findById(data.carId()).orElse(null);
        boolean carInPool = data.carId() == null || (category
                ? memberCars.stream().anyMatch(car -> car.id().equals(data.carId()))
                : season.getCars().stream().anyMatch(car -> car.getId().equals(data.carId())));
        var unavailableCar = carInPool ? null : new RaceCarSelectionService.CarChoice(data.carId(),
                selectedCar == null ? "Unavailable submitted car" : selectedCar.getDisplayName() + (category ? " (not in frozen entry)" : " (not in season pool)"));
        var unavailableEntry = data.carPoolEntryId() != null && selected == null
                ? new RaceCarSelectionService.CarChoice(data.carPoolEntryId(), "Unavailable submitted entry") : null;
        String hint = !category ? fixedCarsHint(season)
                : available.poolState() != CarPoolState.FROZEN ? "Freeze this season's category pool before choosing a car."
                : selected != null && selected.reason() != null ? selected.reason()
                : "Choose one entry, then one concrete car. Saving consumes the whole entry for this home team.";
        var track = data.trackId() == null ? null : trackRepository.findById(data.trackId()).orElse(null);
        boolean trackInPool = data.trackId() == null || season.getTracks().stream()
                .anyMatch(candidate -> candidate.getId().equals(data.trackId()));
        var unavailableTrack = trackInPool ? null : new TrackChoice(data.trackId(),
                track == null ? "Unavailable submitted track" : track.getName() + " (not in season pool)");
        return new RaceService.RaceFormData(data, matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId()), teams,
                category ? List.of() : season.getCars(), season.getTracks(), available.usedCarIds(),
                getUsedTrackIds(season, knownHome, data.id()), carInPool ? null : selectedCar,
                track != null && season.getTracks().stream().noneMatch(t -> t.getId().equals(track.getId())) ? track : null,
                new RaceService.CarSelectionForm(category, available.poolState() == CarPoolState.FROZEN,
                        available.entries(), memberCars, unavailableEntry, unavailableCar, hint, selected != null && selected.consumed()),
                unavailableTrack);
    }

    /** The teams of the matchday's phase, with those the race already names when they have no place there. */
    private List<MatchGroupService.TeamChoice> teamChoices(RaceService.RaceData data) {
        var choices = new ArrayList<>(matchGroups.teamChoices(matchdayRepository.findById(data.matchdayId()).orElseThrow()));
        for (var teamId : Arrays.asList(data.homeTeamId(), data.awayTeamId())) {
            if (teamId != null && choices.stream().noneMatch(choice -> choice.id().equals(teamId))) {
                teamRepository.findById(teamId).ifPresent(team -> choices.add(MatchGroupService.TeamChoice.of(team, null)));
            }
        }
        return choices;
    }

    /** Only the race of a bye has no away team; {@code raceId} is null for a new race. */
    public boolean needsAwayTeam(UUID raceId) {
        return raceId == null || raceRepository.findById(raceId)
                .map(race -> !race.isBye() && (race.getPlayoffMatchup() == null || !race.getPlayoffMatchup().isBye())).orElse(true);
    }

    /** Rejects a distance entered in the other unit, because the stored number would change its meaning. */
    @Transactional(readOnly = true)
    public void requireDistanceUnit(UUID matchdayId, Integer distance, org.ctc.domain.model.RaceDistanceUnit entered) {
        if (matchdayId == null || distance == null || entered == null) return;
        boolean changed = matchdayRepository.findById(matchdayId)
                .filter(matchday -> matchday.getSeason().getRaceDistanceUnit() != entered).isPresent();
        if (changed) {
            throw new BusinessRuleException("This season states the race distance in another unit. Check the distance and save again");
        }
    }

    public List<MatchGroupService.TeamChoice> getTeamChoices(UUID matchdayId) {
        return matchGroups.teamChoices(matchdayRepository.findById(matchdayId)
                .orElseThrow(() -> new org.ctc.domain.exception.EntityNotFoundException("Matchday", matchdayId)));
    }

    public RaceService.ResultsFormData getResultsFormData(UUID raceId) {
        var race = raceRepository.findById(raceId).orElseThrow();
        var data = toRaceData(race);
        var withoutResult = List.<RaceService.RaceResultData>of();

        if (data.results().isEmpty()) {
            var results = new ArrayList<RaceService.RaceResultData>();
			if (race.getHomeTeam() != null) {
				populateDrivers(results, race, race.getHomeTeam());
			}
			if (race.getAwayTeam() != null) {
				populateDrivers(results, race, race.getAwayTeam());
			}
            data = new RaceService.RaceData(data.id(), data.matchdayId(), data.homeTeamId(), data.awayTeamId(),
                    data.trackId(), data.carId(), data.dateTime(), results,
                    data.numberOfLaps(), data.tyreWearMultiplier(), data.fuelConsumptionMultiplier(),
                    data.refuelingSpeed(), data.initialFuel(), data.numberOfRequiredPitStops(),
                    data.timeProgressionMultiplier(), data.weather(), data.timeOfDay(),
                    data.availableTyres(), data.mandatoryTyres(), data.timeProgressionMode(), data.carPoolEntryId(),
                    data.lobbyRulesProfile(), data.startType(), data.slipstream());
        } else if (PlayoffDecisionGuard.isOpen(race)) {
            withoutResult = lineupWithoutResult(race, data.results());
            data.results().addAll(withoutResult);
        }

        return new RaceService.ResultsFormData(data, race, race.getMatchday().getPhase().getRaceScoring(),
                RaceCarPresentation.from(race),
                race.getResults().isEmpty() && raceLineupRepository.findByRaceId(raceId).isEmpty(), withoutResult);
    }

    /** The drivers fielded after the results were saved, without a position. */
    private List<RaceService.RaceResultData> lineupWithoutResult(Race race, List<RaceService.RaceResultData> results) {
        var scored = results.stream().map(RaceService.RaceResultData::driverId).collect(Collectors.toSet());
        return raceLineupRepository.findByRaceId(race.getId()).stream()
                .filter(row -> !scored.contains(row.getDriver().getId()) && LineupTargetRules.competes(race, row.getTeam()))
                .sorted(java.util.Comparator.comparing(RaceLineup::shownPsnId, String.CASE_INSENSITIVE_ORDER))
                .map(row -> new RaceService.RaceResultData(row.getDriver().getId(), row.shownPsnId(),
                row.getTeam().getShortName(), 0, 0, false, RaceOutcome.FINISHED, true, null)).toList();
    }

    public Map<String, Object> getUsedSelections(UUID seasonId, UUID homeTeamId, UUID excludeRaceId) {
        var available = carSelections.availability(seasonId, homeTeamId, excludeRaceId);
        var season = seasonRepository.findById(seasonId)
                .orElseThrow(() -> new org.ctc.domain.exception.EntityNotFoundException("Season", seasonId));
        return Map.of("usedCarIds", available.usedCarIds(),
                "usedTrackIds", getUsedTrackIds(season, homeTeamId, excludeRaceId),
                "entries", available.entries(), "consumedEntryIds", available.consumedEntryIds(),
                "fixedCarsHint", fixedCarsHint(season), "carPoolMode", available.poolMode(), "carPoolState", available.poolState(),
                "fixedCars", season.getCars().stream()
                        .map(car -> new RaceCarSelectionService.CarChoice(car.getId(), car.getDisplayName())).toList(),
                "tracks", season.getTracks().stream().map(track -> new TrackChoice(track.getId(),
                        track.getName() + (track.getCountry() == null ? "" : " (" + track.getCountry() + ")"))).toList());
    }

    private static String fixedCarsHint(Season season) {
        return "Choose from this season's catalog." + (season.limitsHomeSelections() ? " Previously used choices are unavailable." : "");
    }

    public record TrackChoice(UUID id, String label) {}

    private Set<UUID> getUsedTrackIds(Season season, UUID homeTeamId, UUID excludeRaceId) {
        if (homeTeamId == null || !season.limitsHomeSelections()) return Set.of();
        UUID seasonId = season.getId();
        var used = raceRepository.findByMatchdaySeasonId(seasonId).stream()
                .filter(r -> !r.isBye())
                .filter(r -> r.getPlayoffMatchup() == null || !r.getPlayoffMatchup().isBye())
                .filter(r -> r.getHomeTeam() != null && r.getHomeTeam().getId().equals(homeTeamId))
                .filter(r -> excludeRaceId == null || !r.getId().equals(excludeRaceId))
                .filter(r -> r.getTrack() != null)
                .map(r -> r.getTrack().getId())
                .collect(Collectors.toSet());
        reservations.pending(seasonId, false).stream()
                .filter(pending -> homeTeamId.equals(pending.teamId()) && !pending.raceId().equals(excludeRaceId))
                .forEach(pending -> used.add(pending.trackId()));
        return used;
    }

    private void populateDrivers(List<RaceService.RaceResultData> results, Race race, Team team) {
        var allLineups = raceLineupRepository.findByRaceId(race.getId());
        var lineupDrivers = allLineups.stream()
                .filter(lu -> lu.getTeam().getId().equals(team.getId())
                        || lu.getTeam().getParentOrSelf().getId().equals(team.getId()))
                .toList();

        if (!lineupDrivers.isEmpty()) {
            int pos = results.size() + 1;
            for (var lineup : lineupDrivers) {
                results.add(new RaceService.RaceResultData(
                        lineup.getDriver().getId(), lineup.shownPsnId(),
                        lineup.getTeam().getShortName(), pos, pos, false));
                pos++;
            }
        } else {
            var seasonId = race.getMatchday().getSeason().getId();
            var listed = results.stream().map(RaceService.RaceResultData::driverId).collect(Collectors.toSet());
            var seasonDrivers = Stream.concat(Stream.of(team), LineupTargetRules.successorTeams(race, team).stream())
                    .flatMap(registered -> seasonDriverRepository.findBySeasonIdAndTeamId(seasonId, registered.getId()).stream())
                    .filter(sd -> !listed.contains(sd.getDriver().getId())).toList();
            int pos = results.size() + 1;
            for (var sd : seasonDrivers) {
                results.add(new RaceService.RaceResultData(
                        sd.getDriver().getId(), sd.getDriver().getPsnId(),
                        team.getShortName(), pos, pos, false));
                pos++;
            }
        }
    }

    private RaceService.RaceData toRaceData(Race race) {
        var resultDataList = new ArrayList<RaceService.RaceResultData>();
        for (var result : race.getResults()) {
            // Use RaceLineup for team name (Source of Truth), fallback to SeasonDriver
            var lineup = raceLineupRepository.findByRaceIdAndDriverId(race.getId(), result.getDriver().getId());
            String teamShortName = lineup
                    .map(rl -> rl.getTeam().getShortName())
                    .orElseGet(() -> result.getDriver().getSeasonDrivers().stream()
                            .filter(sd -> sd.getSeason().getId().equals(race.getMatchday().getSeason().getId()))
                            .map(sd -> sd.getTeam().getShortName())
                            .findFirst().orElse("?"));
            resultDataList.add(new RaceService.RaceResultData(
                    result.getDriver().getId(), lineup.map(RaceLineup::shownPsnId).orElse(result.getDriver().getPsnId()),
                    teamShortName, result.getPosition(), result.getQualiPosition(),
                    result.isFastestLap(), result.shownOutcome(), result.scoresRacePoints(), null));
        }

        var settings = race.getSettings();
        return new RaceService.RaceData(
                race.getId(), race.getMatchday().getId(),
                race.getHomeTeam() != null ? race.getHomeTeam().getId() : null,
                race.getAwayTeam() != null ? race.getAwayTeam().getId() : null,
                race.getTrack() != null ? race.getTrack().getId() : null,
                race.getCar() != null ? race.getCar().getId() : null,
                race.getDateTime(), resultDataList,
                settings != null ? settings.getNumberOfLaps() : null,
                settings != null ? settings.getTyreWearMultiplier() : null,
                settings != null ? settings.getFuelConsumptionMultiplier() : null,
                settings != null ? settings.getRefuelingSpeed() : null,
                settings != null ? settings.getInitialFuel() : null,
                settings != null ? settings.getNumberOfRequiredPitStops() : null,
                settings != null ? settings.getTimeProgressionMultiplier() : null,
                settings != null ? settings.getWeather() : null,
                settings != null ? settings.getTimeOfDay() : null,
                settings != null ? settings.getAvailableTyres() : null,
                settings != null ? settings.getMandatoryTyres() : null,
                settings != null ? settings.getTimeProgressionMode() : TimeProgressionMode.MULTIPLIER,
                race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(), LobbyRulesProfile.from(race),
                settings == null ? RaceStartType.GRID_FALSE_START : settings.getStartType(),
                settings == null ? RaceSlipstream.REAL : settings.getSlipstream());
    }
}
