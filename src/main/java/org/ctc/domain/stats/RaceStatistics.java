package org.ctc.domain.stats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import org.ctc.domain.model.CarCategory;

/** The figures of the public statistics page over a set of races. */
public final class RaceStatistics {

    /** A driver's average and a team's share of won races count from this number of races. */
    public static final int MIN_RACES = 5;
    private static final int MIN_WINS = 2;
    private static final int TOP_DRIVERS = 5;
    private static final Comparator<Driver> BY_NAME = Comparator.comparing(Driver::psnId, String.CASE_INSENSITIVE_ORDER).thenComparing(Driver::id);

    private final List<RaceFact> races;
    private final List<Team> teams;
    private final List<Driver> drivers;

    /** {@code organisations} counts a sub-team for its parent, as the alltime standings do. */
    public RaceStatistics(List<RaceFact> races, boolean organisations) {
        this.races = List.copyOf(races);
        this.teams = List.copyOf(teams(races, organisations));
        this.drivers = drivers(races);
    }

    /** What a team won of the races it took part in. */
    public record Won(int won, int races) {
        private static final Won NONE = new Won(0, 0);

        public double share() { return races == 0 ? 0 : (double) won / races; }

        public boolean isCounted() { return races >= MIN_RACES; }

        /** Enough races, and at least half of them won. */
        public boolean isStrong() { return isCounted() && 2 * won >= races; }

        private Won plus(boolean victory) { return new Won(won + (victory ? 1 : 0), races + 1); }
    }

    public record Team(UUID id, String name, Map<CarCategory, Won> categories, Won all) {
        public Team { categories = Map.copyOf(categories); }

        /** Never null; without a race in the category it is empty. */
        public Won in(CarCategory category) { return categories.getOrDefault(category, Won.NONE); }
    }

    public record Driver(UUID id, String psnId, int races, int wins, int poles, int fastestLaps, int points) {
        public double average() { return races == 0 ? 0 : (double) points / races; }

        private Driver plus(RaceFact.Start start) {
            return new Driver(id, psnId, races + 1, wins + (start.won() ? 1 : 0), poles + (start.pole() ? 1 : 0),
                    fastestLaps + (start.fastestLap() ? 1 : 0), points + start.points());
        }
    }

    /** {@code rank} is shared by drivers with the same figure. */
    public record Ranked(int rank, Driver driver, int value) { }

    /** Everybody who shares the first place of a category; a list is empty when nobody qualifies. */
    public record CategoryBest(CarCategory category, List<Driver> mostWins, List<Driver> bestAverage, List<Team> strongestTeams) {
        public CategoryBest {
            mostWins = List.copyOf(mostWins);
            bestAverage = List.copyOf(bestAverage);
            strongestTeams = List.copyOf(strongestTeams);
        }
    }

    /** A car or track with its races; {@code mostWins} names drivers from two wins with it. */
    public record Usage<T>(T value, List<RaceFact> races, List<Driver> mostWins) {
        public Usage {
            races = List.copyOf(races);
            mostWins = List.copyOf(mostWins);
        }
    }

    public record Condition(String timeOfDay, WeatherKind weather) { }

    public int races() { return races.size(); }

    public int racesWithLaps() { return (int) races.stream().filter(race -> race.laps() != null).count(); }

    /** The laps of all races that state them. */
    public int laps() { return races.stream().map(RaceFact::laps).filter(Objects::nonNull).mapToInt(Integer::intValue).sum(); }

    public int drivers() { return drivers.size(); }

    public Distribution<RaceFact.Car> cars() { return Distribution.of(races, RaceFact::car, RaceFact.Car::name); }

    public Distribution<RaceFact.Track> tracks() { return Distribution.of(races, RaceFact::track, RaceFact.Track::name); }

    public Distribution<CarCategory> categories() { return Distribution.of(races, RaceFact::category, CarCategory::getLabel); }

    public Distribution<WeatherKind> weather() { return Distribution.of(races, RaceFact::weather, WeatherKind::getLabel); }

    public Distribution<String> manufacturers() {
        return Distribution.of(races, race -> race.car() == null ? null : race.car().manufacturer(), Function.identity());
    }

    public Distribution<String> countries() {
        return Distribution.of(races, race -> race.track() == null ? null : race.track().country(), Function.identity());
    }

    /** Includes races without mandatory tyres as an empty value. */
    public Distribution<String> mandatoryTyres() { return Distribution.of(races, RaceFact::mandatoryTyres, Function.identity()); }

    /** The races that state both the time of day and the weather. */
    public Distribution<Condition> conditions() {
        return Distribution.of(races, race -> race.timeOfDay() == null || race.weather() == null ? null
                : new Condition(race.timeOfDay(), race.weather()), Condition::timeOfDay);
    }

    /** The categories raced in, in their fixed order. */
    public List<CarCategory> racedCategories() {
        return Arrays.stream(CarCategory.values()).filter(category -> races.stream().anyMatch(race -> race.category() == category)).toList();
    }

    /** Every team with a race, the highest share of won races first. */
    public List<Team> teams() { return teams; }

    /** The best share among the strong records, -1 when no team has one. */
    public double bestShare(Function<Team, Won> records) {
        return teams.stream().map(records).filter(Won::isStrong).mapToDouble(Won::share).max().orElse(-1);
    }

    /** At most five drivers with the highest figure above 0. */
    public List<Ranked> top(ToIntFunction<Driver> figure) {
        var best = drivers.stream().filter(driver -> figure.applyAsInt(driver) > 0)
                .sorted(Comparator.comparingInt(figure).reversed().thenComparing(BY_NAME)).limit(TOP_DRIVERS).toList();
        var ranked = new ArrayList<Ranked>();
        for (int index = 0; index < best.size(); index++) {
            int value = figure.applyAsInt(best.get(index));
            boolean shared = index > 0 && ranked.getLast().value() == value;
            ranked.add(new Ranked(shared ? ranked.getLast().rank() : index + 1, best.get(index), value));
        }
        return ranked;
    }

    /** The drivers {@link #top} leaves out although they share the last figure it lists. */
    public int leftOutOfTop(ToIntFunction<Driver> figure) {
        var top = top(figure);
        if (top.size() < TOP_DRIVERS) return 0;
        int last = top.getLast().value();
        return (int) (drivers.stream().filter(driver -> figure.applyAsInt(driver) == last).count() - top.stream().filter(entry -> entry.value() == last).count());
    }

    public List<CategoryBest> bestByCategory() {
        return racedCategories().stream().map(category -> {
            var raced = drivers(races.stream().filter(race -> race.category() == category).toList());
            return new CategoryBest(category, leaders(raced, driver -> driver.wins() > 0, Driver::wins),
                    leaders(raced, driver -> driver.races() >= MIN_RACES && driver.points() > 0, Driver::average), strongest(category));
        }).toList();
    }

    public List<Usage<RaceFact.Car>> carUsage() { return usage(cars(), RaceFact::car); }

    public List<Usage<RaceFact.Track>> trackUsage() { return usage(tracks(), RaceFact::track); }

    private <T> List<Usage<T>> usage(Distribution<T> distribution, Function<RaceFact, T> value) {
        return distribution.counts().stream().map(count -> {
            var raced = races.stream().filter(race -> count.value().equals(value.apply(race))).toList();
            return new Usage<>(count.value(), raced, leaders(drivers(raced), driver -> driver.wins() >= MIN_WINS, Driver::wins));
        }).toList();
    }

    /** The best share wins, then the larger number of races. */
    private List<Team> strongest(CarCategory category) {
        double share = bestShare(team -> team.in(category));
        var best = teams.stream().filter(team -> team.in(category).isStrong() && team.in(category).share() == share).toList();
        int most = best.stream().mapToInt(team -> team.in(category).races()).max().orElse(0);
        return best.stream().filter(team -> team.in(category).races() == most).toList();
    }

    private static List<Driver> leaders(List<Driver> drivers, Predicate<Driver> qualified, ToDoubleFunction<Driver> figure) {
        var candidates = drivers.stream().filter(qualified).toList();
        double best = candidates.stream().mapToDouble(figure).max().orElse(0);
        return candidates.stream().filter(driver -> figure.applyAsDouble(driver) == best).sorted(BY_NAME).toList();
    }

    private static List<Driver> drivers(List<RaceFact> races) {
        var found = new LinkedHashMap<UUID, Driver>();
        for (var race : races) {
            for (var start : race.starts()) {
                found.put(start.driverId(), found.getOrDefault(start.driverId(), new Driver(start.driverId(), start.psnId(), 0, 0, 0, 0, 0)).plus(start));
            }
        }
        return List.copyOf(found.values());
    }

    private static List<Team> teams(List<RaceFact> races, boolean organisations) {
        var names = new LinkedHashMap<UUID, String>();
        var all = new HashMap<UUID, Won>();
        var categories = new HashMap<UUID, Map<CarCategory, Won>>();
        for (var race : races) {
            for (var side : race.sides()) {
                UUID id = organisations ? side.organisationId() : side.teamId();
                names.put(id, organisations ? side.organisation() : side.team());
                all.put(id, all.getOrDefault(id, Won.NONE).plus(side.won()));
                var own = categories.computeIfAbsent(id, key -> new EnumMap<>(CarCategory.class));
                if (race.category() != null) own.put(race.category(), own.getOrDefault(race.category(), Won.NONE).plus(side.won()));
            }
        }
        return names.entrySet().stream().map(entry -> new Team(entry.getKey(), entry.getValue(), categories.get(entry.getKey()), all.get(entry.getKey())))
                .sorted(Comparator.comparingDouble((Team team) -> team.all().share()).reversed()
                        .thenComparing(Comparator.comparingInt((Team team) -> team.all().races()).reversed())
                        .thenComparing(Team::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Team::id)).toList();
    }
}
