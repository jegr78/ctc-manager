package org.ctc.domain.service;

import static org.springframework.util.StringUtils.hasText;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PickTyre;
import org.ctc.domain.model.PickTyreText;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceDistanceUnit;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.RaceSettings;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.Track;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.stats.RaceFact;
import org.ctc.domain.stats.WeatherKind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the races behind the public statistics page once for all its seasons. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RaceStatisticsService {
    /** The manufacturer of concept cars, which are known by their name alone. */
    private static final String GAME = "Gran Turismo";

    private final RaceRepository races;
    private final ScoringService scoring;

    /**
     * Every race of the seasons with a result, walkovers excepted, in the order it was raced. {@code matchdayName} names
     * its matchday and {@code timesOfDay} holds the known spellings.
     */
    public List<RaceFact> races(Collection<Season> seasons, Function<Matchday, String> matchdayName, List<String> timesOfDay) {
        if (seasons.isEmpty()) return List.of();
        var raced = races.findWithResultsBySeasonIdIn(seasons.stream().map(Season::getId).toList()).stream()
                .filter(race -> !WalkoverScoring.isWalkover(race))
                .sorted(Comparator.comparing((Race race) -> race.getMatchday().getSeason(), Season.CHRONOLOGICAL)
                        .thenComparingInt(race -> race.getMatchday().getPhase().getSortIndex())
                        .thenComparingInt(race -> race.getMatchday().getSortIndex())
                        .thenComparing(Race::getDateTime, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(Race::getId))
                .toList();
        if (raced.isEmpty()) return List.of();
        var ids = raced.stream().map(Race::getId).toList();
        races.findWithPenaltyRevisionsByIdIn(ids);
        var lineups = scoring.lineupsByRace(ids);
        return raced.stream().map(race -> fact(race, matchdayName, timesOfDay, lineups)).toList();
    }

    private RaceFact fact(Race race, Function<Matchday, String> matchdayName, List<String> timesOfDay, Map<UUID, Map<UUID, RaceLineup>> lineups) {
        var matchday = race.getMatchday();
        var season = matchday.getSeason();
        var settings = Optional.ofNullable(race.getSettings());
        return new RaceFact(race.getId(), season.getId(), matchday.getId(), matchdayName.apply(matchday),
                (race.getHomeTeam() == null ? "TBD" : race.getHomeTeam().getShortName()) + " vs " + race.awayLabel(),
                car(race.getCar()), track(race.getTrack()),
                season.getRaceDistanceUnit() == RaceDistanceUnit.LAPS ? settings.map(RaceSettings::getNumberOfLaps).orElse(null) : null,
                settings.map(RaceSettings::getWeather).map(WeatherKind::of).orElse(null),
                settings.map(RaceSettings::getTimeOfDay).map(time -> timeOfDay(time, timesOfDay)).orElse(null),
                settings.map(RaceSettings::getMandatoryTyres).map(RaceStatisticsService::tyres).orElse(null),
                sides(race, season, lineups),
                race.getResults().stream().filter(WalkoverScoring::countsForDriverStatistics).map(RaceStatisticsService::start).toList());
    }

    private List<RaceFact.Side> sides(Race race, Season season, Map<UUID, Map<UUID, RaceLineup>> lineups) {
        if (race.getHomeTeam() == null || race.getAwayTeam() == null) return List.of();
        var totals = scoring.calculateRaceTotals(race, race.getHomeTeam().getId(), lineups);
        int home = totals.home().official();
        int away = totals.away().official();
        return List.of(side(season.activeTeam(race.getHomeTeam()), home > away), side(season.activeTeam(race.getAwayTeam()), away > home));
    }

    private static RaceFact.Side side(Team team, boolean won) {
        var organisation = team.getParentOrSelf();
        return new RaceFact.Side(team.getId(), team.getShortName(), organisation.getId(), organisation.getShortName(), won);
    }

    private static RaceFact.Start start(RaceResult result) {
        return new RaceFact.Start(result.getDriver().getId(), result.getDriver().getPsnId(),
                result.shownOutcome() == RaceOutcome.FINISHED && result.getClassificationPosition() == 1,
                result.getQualiPosition() == 1, result.isFastestLap(), result.getPointsTotal());
    }

    private static RaceFact.Car car(Car car) {
        if (car == null) return null;
        String maker = car.getManufacturer().strip();
        String name = car.getName().strip();
        return new RaceFact.Car(car.getId(), maker.equals(GAME) || name.contains(maker) ? name : maker + " " + name, maker,
                car.getCategory(), car.getImageUrl());
    }

    private static RaceFact.Track track(Track track) {
        return track == null ? null : new RaceFact.Track(track.getId(), track.getName().strip(),
                hasText(track.getCountry()) ? track.getCountry().strip() : null, track.getImageUrl());
    }

    private static String timeOfDay(String stored, List<String> known) {
        if (stored.isBlank()) return null;
        return known.stream().filter(stored.strip()::equalsIgnoreCase).findFirst().orElse(stored.strip());
    }

    /** "RS + RM", empty for none, null for a blank text; an unknown spelling stays as stored. */
    static String tyres(String stored) {
        if (stored.isBlank()) return null;
        return known(stored.strip()).map(tyres -> tyres.stream().sorted().map(Enum::name).collect(Collectors.joining(" + "))).orElse(stored.strip());
    }

    private static Optional<Set<PickTyre>> known(String stored) {
        try {
            return PickTyreText.read(stored, true);
        } catch (BusinessRuleException malformed) {
            return Optional.empty();
        }
    }
}
