package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.CarCategory;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.RaceStatisticsService;
import org.ctc.domain.stats.Distribution;
import org.ctc.domain.stats.RaceFact;
import org.ctc.domain.stats.RaceStatistics;
import org.ctc.domain.stats.WeatherKind;
import org.ctc.gt7sync.environment.GtPlanetEnvironmentSource;
import org.ctc.sitegen.model.HeatGrey;
import org.ctc.sitegen.model.StatisticsView;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/** Writes {@code statistics.html} over all seasons and {@code season/<id>/statistics.html} for each of them. */
@Service
@RequiredArgsConstructor
public class StatisticsPageGenerator {
    private static final int SHOWN_BARS = 10;
    private static final int SHOWN_NAMES = 3;
    private static final int SHOWN_PICTURES = 6;
    /** A narrower segment has no room for its share. */
    private static final double LABELLED_SEGMENT = .11;
    private static final double RING = 2 * Math.PI * 70;
    private static final String NOTHING = "–";
    private static final String TOO_FEW = "Not enough races";

    private final TemplateWriter templateWriter;
    private final RaceStatisticsService statistics;
    private final MatchdayTitles titles;

    /**
     * Writes one page for all {@code seasons} (chronological) and one for each. {@code playoffSeasons} have a playoff page,
     * {@code careerDrivers} a career page, and {@code pictures} turns a stored picture URL into a path below the site root, null without one.
     */
    public void generate(Path outPath, List<Season> seasons, Set<UUID> playoffSeasons, Set<UUID> careerDrivers, UnaryOperator<String> pictures,
                         String activeSeasonId, String activeSeasonName, SiteGeneratorService.GenerationResult result) throws IOException {
        var times = GtPlanetEnvironmentSource.timesOfDay();
        var races = statistics.races(seasons, titles::matchdayTitle, times);
        var copied = new HashMap<String, Optional<String>>();
        var site = new Site(seasons, labels(seasons), races, times, playoffSeasons, careerDrivers,
                url -> url == null ? null : copied.computeIfAbsent(url, key -> Optional.ofNullable(pictures.apply(key))).orElse(null));
        write(site, null, outPath, activeSeasonId, activeSeasonName, result);
        for (var season : seasons) write(site, season, outPath, activeSeasonId, activeSeasonName, result);
    }

    /** What every page of one generation shares. */
    private record Site(List<Season> seasons, Map<UUID, String> labels, List<RaceFact> races, List<String> times, Set<UUID> playoffSeasons,
                        Set<UUID> careerDrivers, UnaryOperator<String> pictures) { }

    private void write(Site site, Season season, Path outPath, String activeSeasonId, String activeSeasonName,
                       SiteGeneratorService.GenerationResult result) throws IOException {
        var context = new Context(Locale.ENGLISH);
        context.setVariable("view", view(site, season));
        context.setVariable("pageTitle", season == null ? "Statistics" : "Statistics · " + season.title());
        if (season != null) {
            context.setVariable("season", season);
            context.setVariable("hasPlayoff", site.playoffSeasons().contains(season.getId()));
        }
        context.setVariable("currentPage", "statistics");
        context.setVariable("seasonName", season == null ? null : season.title());
        context.setVariable("breadcrumbCurrent", "Statistics");
        Path file = outPath.resolve(address(season));
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        templateWriter.write("site/statistics", context, file, outPath, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private static String address(Season season) {
        return season == null ? SiteAddresses.STATISTICS : SiteAddresses.inSeason(season.getId(), SiteAddresses.STATISTICS);
    }

    /** The year of each season, with its number when several share the year. */
    private static Map<UUID, String> labels(List<Season> seasons) {
        var perYear = seasons.stream().collect(Collectors.groupingBy(Season::getYear, Collectors.counting()));
        return seasons.stream().collect(Collectors.toMap(Season::getId,
                season -> season.getYear() + (perYear.get(season.getYear()) > 1 ? " #" + season.getNumber() : "")));
    }

    private static StatisticsView view(Site site, Season season) {
        var races = season == null ? site.races() : site.races().stream().filter(race -> race.seasonId().equals(season.getId())).toList();
        var figures = new RaceStatistics(races, season == null);
        var links = Stream.concat(Stream.of(new StatisticsView.SeasonLink(address(null), "All seasons", season == null)),
                site.seasons().reversed().stream().map(each -> new StatisticsView.SeasonLink(address(each), each.title(), each.equals(season)))).toList();
        var listings = races.isEmpty() ? List.<StatisticsView.Listing>of() : List.of(cars(figures, site), tracks(figures, site));
        return new StatisticsView(links, figures(figures), leaders(figures, site.pictures()),
                bars("Car categories", "Races per category", figures.categories(), CarCategory::getLabel), mix(site, season), conditions(figures, site.times()),
                donut(figures.weather()), tyres(figures.mandatoryTyres()),
                bars("Track countries", "Races per country", figures.countries(), Function.identity()),
                bars("Manufacturers", "Races per manufacturer", figures.manufacturers(), Function.identity()),
                List.of(top(figures, "Wins", "Race wins", RaceStatistics.Driver::wins, site, season),
                        top(figures, "Poles", "First place in qualifying", RaceStatistics.Driver::poles, site, season),
                        top(figures, "Fastest laps", "Fastest lap of the race", RaceStatistics.Driver::fastestLaps, site, season)),
                figures.bestByCategory().stream().map(StatisticsPageGenerator::best).toList(), teams(figures), listings);
    }

    private static List<StatisticsView.Figure> figures(RaceStatistics figures) {
        return List.of(figure("Races", figures.races()), laps(figures), figure("Different cars", figures.cars().counts().size()),
                figure("Different tracks", figures.tracks().counts().size()), figure("Drivers", figures.drivers()));
    }

    /** Says how many races the laps come from when some state none. */
    private static StatisticsView.Figure laps(RaceStatistics figures) {
        int stated = figures.racesWithLaps();
        if (stated == figures.races()) return figure("Race laps", figures.laps());
        if (stated == 0) return new StatisticsView.Figure("Race laps", NOTHING, null);
        return new StatisticsView.Figure("Race laps", figure("", figures.laps()).value(), "in " + stated + " of " + races(figures.races()));
    }

    private static StatisticsView.Figure figure(String label, int value) {
        return new StatisticsView.Figure(label, String.format(Locale.ENGLISH, "%,d", value), null);
    }

    private static List<StatisticsView.Leader> leaders(RaceStatistics figures, UnaryOperator<String> pictures) {
        return Stream.of(leader("Most used car", "cars", figures.cars(), RaceFact.Car::name, RaceFact.Car::imageUrl, pictures, false),
                leader("Most used track", "tracks", figures.tracks(), RaceFact.Track::name, RaceFact.Track::imageUrl, pictures, true))
                .filter(Objects::nonNull).toList();
    }

    private static <T> StatisticsView.Leader leader(String label, String plural, Distribution<T> distribution, Function<T, String> name,
                                                    Function<T, String> imageUrl, UnaryOperator<String> pictures, boolean track) {
        var first = distribution.leaders();
        if (first.isEmpty()) return null;
        boolean shared = first.size() > 1;
        var shown = first.stream().limit(SHOWN_PICTURES).map(value -> new StatisticsView.Picture(pictures.apply(imageUrl.apply(value)),
                shared ? name.apply(value) : "")).filter(picture -> picture.src() != null).toList();
        return new StatisticsView.Leader(label, shared ? first.size() + " " + plural + " share first place" : name.apply(first.getFirst()),
                races(distribution.most()) + (shared ? " each" : ""), shared ? names(first, name) : null, shown, track);
    }

    private static <T> StatisticsView.Bars bars(String title, String note, Distribution<T> distribution, Function<T, String> name) {
        return bars(title, note, distribution.counts(), distribution.total(), name);
    }

    private static <T> StatisticsView.Bars bars(String title, String note, List<Distribution.Count<T>> counts, int total, Function<T, String> name) {
        int most = counts.isEmpty() ? 0 : counts.getFirst().races();
        var bars = counts.stream().limit(SHOWN_BARS).map(count -> {
            String label = name.apply(count.value());
            return new StatisticsView.Bar(label, count.races(), count.races() == most, "--share:" + decimal(100.0 * count.races() / most) + "%",
                    label + ": " + races(count.races()) + ", " + percent(count.races(), total));
        }).toList();
        return new StatisticsView.Bars(title, note, bars, counts.size() > SHOWN_BARS ? "and " + (counts.size() - SHOWN_BARS) + " more" : null);
    }

    private static StatisticsView.Bars tyres(Distribution<String> tyres) {
        int without = tyres.races("");
        String note = tyres.total() == 0 ? "Races per combination"
                : percent(without, tyres.total()) + " of the races (" + without + ") had no mandatory tyres";
        return bars("Mandatory tyres", note, tyres.counts().stream().filter(count -> !count.value().isEmpty()).toList(), tyres.total(), Function.identity());
    }

    private static StatisticsView.Mix mix(Site site, Season chosen) {
        var bySeason = new LinkedHashMap<Season, Distribution<CarCategory>>();
        for (var season : site.seasons()) {
            var categories = new RaceStatistics(site.races().stream().filter(race -> race.seasonId().equals(season.getId())).toList(), false).categories();
            if (categories.total() > 0) bySeason.put(season, categories);
        }
        var raced = Arrays.stream(CarCategory.values()).filter(category -> bySeason.values().stream().anyMatch(found -> found.races(category) > 0)).toList();
        var rows = new ArrayList<StatisticsView.MixRow>();
        bySeason.forEach((season, categories) -> {
            String label = site.labels().get(season.getId());
            var segments = raced.stream().filter(category -> categories.races(category) > 0).map(category -> {
                int races = categories.races(category);
                String share = percent(races, categories.total());
                return new StatisticsView.Segment(css(category), "--races:" + races, (double) races / categories.total() > LABELLED_SEGMENT ? share : "",
                        label + ", " + category.getLabel() + ": " + races(races) + ", " + share);
            }).toList();
            rows.add(new StatisticsView.MixRow(label, chosen != null && !chosen.equals(season), segments,
                    raced.stream().map(category -> String.valueOf(categories.races(category))).toList()));
        });
        return new StatisticsView.Mix(rows, raced.stream().map(category -> new StatisticsView.Key(css(category), category.getLabel())).toList());
    }

    private static String css(CarCategory category) {
        return "st-" + category.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static StatisticsView.Heat conditions(RaceStatistics figures, List<String> knownTimes) {
        var conditions = figures.conditions();
        if (conditions.total() == 0) return conditions(List.of(), List.of());
        var unknown = conditions.counts().stream().map(count -> count.value().timeOfDay()).filter(time -> !knownTimes.contains(time)).distinct().sorted();
        var rows = Stream.concat(knownTimes.stream(), unknown).map(time -> new StatisticsView.HeatRow(time, Arrays.stream(WeatherKind.values()).map(weather -> {
            int races = conditions.races(new RaceStatistics.Condition(time, weather));
            String tip = time + ", " + weather.getLabel() + ": " + races(races);
            if (races == 0) return none(tip);
            boolean top = races == conditions.most();
            // The square root keeps the many small counts apart from each other.
            return cell(String.valueOf(races), null, top, Math.sqrt((double) races / conditions.most()), tip);
        }).toList())).toList();
        return conditions(Arrays.stream(WeatherKind.values()).map(WeatherKind::getLabel).toList(), rows);
    }

    private static StatisticsView.Heat conditions(List<String> columns, List<StatisticsView.HeatRow> rows) {
        return new StatisticsView.Heat("Time of day", "Races per time of day and weather", "", columns, rows);
    }

    private static StatisticsView.Heat teams(RaceStatistics figures) {
        var records = new LinkedHashMap<String, Function<RaceStatistics.Team, RaceStatistics.Won>>();
        for (var category : figures.racedCategories()) records.put(category.getLabel(), team -> team.in(category));
        records.put("All", RaceStatistics.Team::all);
        var best = new HashMap<String, Double>();
        records.forEach((column, record) -> best.put(column, figures.bestShare(record)));
        var rows = figures.teams().stream().map(team -> new StatisticsView.HeatRow(team.name(), records.entrySet().stream().map(column -> {
            var record = column.getValue().apply(team);
            String tip = team.name() + ", " + column.getKey() + ": " + record.won() + " of " + races(record.races()) + " won";
            if (record.races() == 0) return none(team.name() + ", " + column.getKey() + ": 0 races");
            String detail = record.won() + "/" + record.races();
            if (!record.isCounted()) return new StatisticsView.Cell(null, detail, "st-few", null, tip);
            return cell(percent(record.won(), record.races()), detail, record.isStrong() && record.share() == best.get(column.getKey()), record.share(), tip);
        }).toList())).toList();
        return new StatisticsView.Heat("Team", "Share of races won per team and category", "st-heat-teams", List.copyOf(records.keySet()), rows);
    }

    private static StatisticsView.Cell none(String tip) {
        return new StatisticsView.Cell(null, null, "st-none", null, tip);
    }

    /** {@code intensity} from 0 to 1 becomes a grey from dark to light, with text that contrasts. */
    private static StatisticsView.Cell cell(String value, String detail, boolean top, double intensity, String tip) {
        if (top) return new StatisticsView.Cell(value, detail, "st-top-value", null, tip);
        var grey = HeatGrey.of(intensity);
        return new StatisticsView.Cell(value, detail, grey.getCss(), grey.getStyle(), tip);
    }

    private static StatisticsView.Donut donut(Distribution<WeatherKind> weather) {
        var slices = new ArrayList<StatisticsView.Slice>();
        double offset = 0;
        for (var kind : weather.total() == 0 ? new WeatherKind[0] : WeatherKind.values()) {
            int races = weather.races(kind);
            double length = RING * races / weather.total();
            String share = percent(races, weather.total());
            slices.add(new StatisticsView.Slice(kind.getLabel(), "st-" + kind.name().toLowerCase(Locale.ROOT), races, share,
                    decimal(Math.max(length - 2, 1)) + " " + decimal(RING), decimal(-offset), kind.getLabel() + ": " + races(races) + ", " + share));
            offset += length;
        }
        return new StatisticsView.Donut(weather.total(), slices);
    }

    private static StatisticsView.Top top(RaceStatistics figures, String title, String note, ToIntFunction<RaceStatistics.Driver> figure, Site site, Season season) {
        var top = figures.top(figure);
        int more = figures.leftOutOfTop(figure);
        return new StatisticsView.Top(title, note, top.stream().map(entry ->
                new StatisticsView.TopRow(entry.rank(), entry.driver().psnId(), driver(entry.driver().id(), site, season), entry.value())).toList(),
                more == 0 ? null : "+" + more + " more with " + top.getLast().value());
    }

    /** The career page over all seasons, the season's profile on its page; null for a driver without a career page. */
    private static String driver(UUID id, Site site, Season season) {
        if (season != null) return SiteAddresses.inSeason(season.getId(), SiteAddresses.driver(id));
        return site.careerDrivers().contains(id) ? SiteAddresses.driverCareer(id) : null;
    }

    private static StatisticsView.Best best(RaceStatistics.CategoryBest best) {
        return new StatisticsView.Best(best.category().getLabel(),
                entry(best.mostWins(), "No winner", RaceStatistics.Driver::psnId, driver -> driver.wins() + (driver.wins() == 1 ? " win" : " wins")),
                entry(best.bestAverage(), TOO_FEW, RaceStatistics.Driver::psnId, driver -> String.format(Locale.ENGLISH, "%.1f points", driver.average())
                        + (best.bestAverage().size() > 1 ? "" : " in " + races(driver.races()))),
                entry(best.strongestTeams(), TOO_FEW, RaceStatistics.Team::name, team -> team.in(best.category()).won() + " of "
                        + team.in(best.category()).races() + " races won"));
    }

    private static <T> StatisticsView.Entry entry(List<T> first, String nobody, Function<T, String> name, Function<T, String> detail) {
        if (first.isEmpty()) return new StatisticsView.Entry(nobody, null);
        return new StatisticsView.Entry(names(first, name), detail.apply(first.getFirst()) + (first.size() > 1 ? " each" : ""));
    }

    private static StatisticsView.Listing cars(RaceStatistics figures, Site site) {
        int total = figures.cars().total();
        return new StatisticsView.Listing("cars", "Cars", "Car or category", "car", "Car", "Category", figures.carUsage().stream().map(usage -> item(usage,
                usage.value().name(), usage.value().category() == null ? null : usage.value().category().getLabel(), total, site,
                race -> race.track() == null ? null : race.track().name())).toList());
    }

    private static StatisticsView.Listing tracks(RaceStatistics figures, Site site) {
        int total = figures.tracks().total();
        return new StatisticsView.Listing("tracks", "Tracks", "Track or country", "track", "Track", "Country", figures.trackUsage().stream().map(usage -> item(usage,
                usage.value().name(), usage.value().country(), total, site, race -> race.car() == null ? null : race.car().name())).toList());
    }

    private static <T> StatisticsView.Item item(RaceStatistics.Usage<T> usage, String name, String attribute, int total, Site site,
                                                Function<RaceFact, String> other) {
        var links = usage.races().stream().map(race -> new StatisticsView.RaceLink(SiteAddresses.race(race.seasonId(), race.matchdayId(), race.raceId()),
                site.labels().get(race.seasonId()) + " · " + race.matchday() + " · " + race.pairing(), other.apply(race))).toList();
        String wins = usage.mostWins().isEmpty() ? NOTHING
                : names(usage.mostWins(), RaceStatistics.Driver::psnId) + " (" + usage.mostWins().getFirst().wins() + ")";
        return new StatisticsView.Item(name, attribute == null ? NOTHING : attribute, usage.races().size(), percent(usage.races().size(), total), wins,
                (attribute == null ? name : name + " " + attribute).toLowerCase(Locale.ENGLISH), links);
    }

    /** The first three names and the number of the others. */
    private static <T> String names(List<T> values, Function<T, String> name) {
        String shown = values.stream().limit(SHOWN_NAMES).map(name).collect(Collectors.joining(", "));
        return values.size() > SHOWN_NAMES ? shown + " +" + (values.size() - SHOWN_NAMES) + " more" : shown;
    }

    private static String races(int number) { return number == 1 ? "1 race" : number + " races"; }

    /** Rounded, but never 0% for a share above nothing and never 100% for one below everything. */
    private static String percent(int part, int total) {
        long rounded = total == 0 ? 0 : Math.round(100.0 * part / total);
        if (part > 0 && rounded == 0) return "<1%";
        return part < total && rounded == 100 ? ">99%" : rounded + "%";
    }

    private static String decimal(double value) { return String.format(Locale.ROOT, "%.2f", value); }
}
