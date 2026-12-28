package org.ctc.dataimport;

import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.GoogleApiException;
import org.ctc.discord.model.DiscordPost;
import org.ctc.discord.model.DiscordPostType;
import org.ctc.discord.repository.DiscordPostRepository;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.CarPoolMode;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PickTyre;
import org.ctc.domain.model.PickTyreSelection;
import org.ctc.domain.model.PickTyreText;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceDistanceUnit;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RaceSettingsValues;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.Track;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.model.WeatherPreset;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.RaceService;
import org.springframework.stereotype.Service;

/** Reads lobby settings spreadsheets into existing races. A value a sheet does not state never changes the race. */
@Slf4j
@Service
@RequiredArgsConstructor
public class LobbySettingsImportService {

    public static final int MAX_SHEETS = 10;
    private static final Pattern RACE_SUFFIX = Pattern.compile("\\s+[-–]\\s+(?:Race|Leg) (\\d)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern RACE_TAB = Pattern.compile("race\\s*(\\d)", Pattern.CASE_INSENSITIVE);

    private final GoogleSheetsService sheets;
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RaceService raceService;
    private final MatchdayPickRepository picks;
    private final DiscordPostRepository posts;
    private final EntityManager entities;

    public record RaceChoice(UUID id, String label) { }

    /** {@code current} is the different value the race has now, or null. */
    public record Field(String label, String value, String current) {
        Field(String label, String value) { this(label, value, null); }
    }

    /** One race tab; without a {@code raceId} the {@code reason} says why no race is preselected. */
    public record Entry(String spreadsheetId, String tab, String roomName, String fingerprint, UUID raceId, String reason,
                        List<Field> fields, List<String> open) {
        public boolean changesValues() { return fields.stream().anyMatch(field -> field.current() != null); }
    }

    public record Preview(List<Entry> entries, List<String> problems, List<RaceChoice> races) { }

    public record Selection(String spreadsheetId, String tab, String fingerprint, UUID raceId) { }

    public record Outcome(UUID raceId, String label, boolean saved, String message) { }

    private record Resolved(Track track, Car car, Integer distance, List<Field> fields, List<String> open) {
        String fingerprint() { return Integer.toHexString((fields + "|" + open).hashCode()); }
    }

    private record Target(UUID raceId, String reason) { }

    public Preview preview(UUID seasonId, String links) {
        var season = season(seasonId);
        var seasonRaces = seasonRaces(seasonId);
        var entries = new ArrayList<Entry>();
        var problems = new ArrayList<String>();
        var read = new HashSet<String>();
        var retry = new GoogleSheetRetry();
        for (String link : links(links)) {
            try {
                String id = sheets.extractSpreadsheetId(link);
                if (!read.add(id)) continue;
                var tabs = retry.read(() -> read(id));
                if (tabs.isEmpty()) problems.add(link + ": no lobby settings found");
                for (var sheet : tabs) {
                    var resolved = resolve(season, sheet, tabs.size() == 1);
                    var target = raceFor(season, seasonRaces, sheet, tabs.size());
                    entries.add(new Entry(id, sheet.tab(), sheet.roomName(), resolved.fingerprint(), target.raceId(), target.reason(),
                            compared(resolved.fields(), seasonRaces, target.raceId()), resolved.open()));
                }
            } catch (GoogleApiException failure) {
                problems.add(link + ": " + GoogleSheetError.of(failure, "lobby settings preview").message());
            } catch (IllegalArgumentException invalid) {
                problems.add(link + ": " + invalid.getMessage());
            }
        }
        return new Preview(entries, problems, choices(seasonRaces));
    }

    /** Reads the spreadsheets again, so a tab that changed since the preview is not saved. */
    public List<Outcome> save(UUID seasonId, List<Selection> selections) {
        if (seasonId == null) throw new BusinessRuleException("Choose a season");
        var chosen = selections.stream().filter(selection -> selection.raceId() != null).toList();
        if (chosen.isEmpty()) throw new BusinessRuleException("Choose a race for at least one sheet");
        var ids = new HashSet<UUID>();
        for (var selection : chosen) {
            if (!ids.add(selection.raceId())) throw new BusinessRuleException("Choose every race only once");
        }
        var read = new LinkedHashMap<String, List<LobbySheet>>();
        var failures = new LinkedHashMap<String, String>();
        var retry = new GoogleSheetRetry();
        for (var id : chosen.stream().map(Selection::spreadsheetId).collect(Collectors.toCollection(LinkedHashSet::new))) {
            try {
                read.put(id, retry.read(() -> read(id)));
            } catch (GoogleApiException failure) {
                failures.put(id, GoogleSheetError.of(failure, "lobby settings import").message());
            }
        }
        var outcomes = new ArrayList<Outcome>();
        for (var selection : chosen) {
            outcomes.add(failures.containsKey(selection.spreadsheetId())
                    ? new Outcome(selection.raceId(), selection.tab(), false, failures.get(selection.spreadsheetId()))
                    : save(seasonId, selection, read.get(selection.spreadsheetId())));
        }
        return outcomes;
    }

    private Outcome save(UUID seasonId, Selection selection, List<LobbySheet> tabs) {
        String label = selection.tab();
        try {
            var race = races.findById(selection.raceId()).orElseThrow(() -> new EntityNotFoundException("Race", selection.raceId()));
            label = label(race);
            var season = race.getMatchday().getSeason();
            if (!season.getId().equals(seasonId)) return new Outcome(race.getId(), label, false, "The race belongs to another season");
            if (!isPaired(race)) return new Outcome(race.getId(), label, false, "The race needs two teams");
            var sheet = tabs.stream().filter(tab -> tab.tab().equals(selection.tab())).findFirst();
            var resolved = sheet.map(tab -> resolve(season, tab, tabs.size() == 1));
            if (resolved.isEmpty() || !resolved.get().fingerprint().equals(selection.fingerprint())) {
                return new Outcome(race.getId(), label, false, "The sheet or the season changed since the preview. Preview it again.");
            }
            var result = store(race, season, sheet.get(), resolved.get());
            return result.success() ? new Outcome(race.getId(), label, true, result.message())
                    : rejected(selection, label, result.message());
        } catch (BusinessRuleException | EntityNotFoundException rejected) {
            return rejected(selection, label, rejected.getMessage());
        } catch (RuntimeException failure) {
            log.error("Could not save imported lobby settings for race {}", selection.raceId(), failure);
            return rejected(selection, label, "The race could not be saved. See the server log.");
        }
    }

    /** The request keeps one session, so changes of a rejected race must not reach the next save. */
    private Outcome rejected(Selection selection, String label, String message) {
        entities.clear();
        return new Outcome(selection.raceId(), label, false, message);
    }

    private RaceService.SaveResult store(Race race, Season season, LobbySheet sheet, Resolved found) {
        var kept = RaceSettingsValues.from(race.getSettings());
        boolean statesProgression = Boolean.TRUE.equals(sheet.equalConditions()) || sheet.timeMultiplier() != null;
        var mode = !statesProgression ? kept.timeProgressionMode()
                : Boolean.TRUE.equals(sheet.equalConditions()) ? TimeProgressionMode.EQUAL_CONDITIONS : TimeProgressionMode.MULTIPLIER;
        var multiplier = !statesProgression ? kept.timeProgressionMultiplier()
                : mode == TimeProgressionMode.EQUAL_CONDITIONS ? null : sheet.timeMultiplier();
        var track = found.track() == null ? race.getTrack() : found.track();
        var car = found.car() == null ? race.getCar() : found.car();
        return raceService.saveRace(race.getId(), race.getMatchday().getId(), race.getHomeTeam().getId(), race.getAwayTeam().getId(),
                track == null ? null : track.getId(), car == null ? null : car.getId(), race.getDateTime(),
                or(found.distance(), kept.laps()), or(sheet.tyreWear(), kept.tyreWear()), or(sheet.fuelConsumption(), kept.fuelConsumption()),
                or(sheet.refuelingSpeed(), kept.refuelingSpeed()), or(sheet.initialFuel(), kept.initialFuel()),
                or(sheet.requiredPitStops(), kept.requiredPitStops()), mode, multiplier, or(sheet.weather(), kept.weather()),
                or(sheet.timeOfDay(), kept.timeOfDay()), or(sheet.availableTyres(), kept.availableTyres()),
                or(sheet.mandatoryTyres(), kept.mandatoryTyres()), race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(),
                season.getLobbyRulesProfile(), or(sheet.startType(), kept.startType()), or(sheet.slipstream(), kept.slipstream()),
                race.getHomeTeam().getId());
    }

    private static <T> T or(T stated, T kept) { return stated == null ? kept : stated; }

    private Resolved resolve(Season season, LobbySheet sheet, boolean onlyRaceTab) {
        var fields = new ArrayList<Field>();
        var open = new ArrayList<String>();
        var track = one(season.getTracks(), Track::getName, sheet.track());
        add(fields, open, "Track", track == null ? null : track.getName(),
                sheet.track() == null ? null : "\"" + sheet.track() + "\" is not exactly one track of this season");
        var car = onlyRaceTab && season.getCarPoolMode() == CarPoolMode.FIXED_CARS ? car(season, sheet.tab()) : null;
        add(fields, open, "Car", car == null ? null : car.getDisplayName(), season.getCarPoolMode() != CarPoolMode.FIXED_CARS
                ? "this season has a category pool, choose the entry in the race" : onlyRaceTab ? "the tab \"" + sheet.tab() + "\" is not exactly one car of this season" : null);
        var unit = season.getRaceDistanceUnit();
        Integer distance = !sheet.hasDistance() ? null : unit == RaceDistanceUnit.LAPS ? sheet.laps() : sheet.minutes();
        add(fields, open, "Race distance", distance == null ? null : distance + (unit == RaceDistanceUnit.LAPS ? " laps" : " minutes"),
                sheet.hasDistance() ? "the sheet states " + (sheet.laps() == null ? sheet.minutes() + " minutes" : sheet.laps() + " laps")
                        + ", this season races by " + (unit == RaceDistanceUnit.LAPS ? "laps" : "minutes") : null);
        add(fields, open, "Weather", weather(sheet.weather()), sheet.weatherProblem());
        add(fields, open, "Time of day", sheet.timeOfDay(), null);
        add(fields, open, "Time progression", Boolean.TRUE.equals(sheet.equalConditions()) ? "Equal Conditions"
                : times(sheet.timeMultiplier()), null);
        add(fields, open, "Tyre wear", times(sheet.tyreWear()), null);
        add(fields, open, "Fuel consumption", times(sheet.fuelConsumption()), null);
        add(fields, open, "Refueling speed", sheet.refuelingSpeed() == null ? null : sheet.refuelingSpeed() + " l/s", null);
        add(fields, open, "Initial fuel", sheet.initialFuel(), null);
        add(fields, open, "Mandatory pit stops", sheet.requiredPitStops() == null ? null : sheet.requiredPitStops().toString(), null);
        add(fields, open, "Available tyres", tyres(season, sheet.availableTyres(), false), null);
        add(fields, open, "Mandatory tyres", tyres(season, sheet.mandatoryTyres(), true), null);
        add(fields, open, "Start type", sheet.startType() == null ? null : sheet.startType().getLabel(), null);
        add(fields, open, "Slipstream", sheet.slipstream() == null ? null : sheet.slipstream().getLabel(), null);
        open.add("Start time");
        return new Resolved(track, car, distance, List.copyOf(fields), List.copyOf(open));
    }

    /** Named and completed like in the race form, else the text of the sheet, which the save then rejects. */
    private static String tyres(Season season, String text, boolean mandatory) {
        if (text == null) return null;
        try {
            var read = PickTyreText.read(text, mandatory).orElse(null);
            if (read == null) return text;
            if (read.isEmpty()) return "None";
            var tyres = mandatory ? read : PickTyreSelection.withAutomaticWetTyres(season.getLobbyRulesProfile(), read);
            return Arrays.stream(PickTyre.values()).filter(tyres::contains).map(Enum::name).collect(Collectors.joining(", "));
        } catch (BusinessRuleException invalid) {
            return text;
        }
    }

    private static List<Field> compared(List<Field> fields, List<Race> seasonRaces, UUID raceId) {
        var current = seasonRaces.stream().filter(race -> race.getId().equals(raceId)).findFirst().map(LobbySettingsImportService::current).orElse(Map.of());
        return fields.stream().map(field -> new Field(field.label(), field.value(),
                Objects.equals(current.get(field.label()), field.value()) ? null : current.get(field.label()))).toList();
    }

    private static Map<String, String> current(Race race) {
        var values = new HashMap<String, String>();
        values.put("Track", race.getTrack() == null ? null : race.getTrack().getName());
        values.put("Car", race.getCar() == null ? null : race.getCar().getDisplayName());
        if (race.getSettings() == null) return values;
        var settings = RaceSettingsValues.from(race.getSettings());
        var unit = race.getMatchday().getSeason().getRaceDistanceUnit();
        values.put("Race distance", settings.laps() == null ? null : settings.laps() + (unit == RaceDistanceUnit.LAPS ? " laps" : " minutes"));
        values.put("Weather", weather(settings.weather()));
        values.put("Time of day", settings.timeOfDay());
        values.put("Time progression", settings.timeProgressionMode() == TimeProgressionMode.EQUAL_CONDITIONS ? "Equal Conditions"
                : times(settings.timeProgressionMultiplier()));
        values.put("Tyre wear", times(settings.tyreWear()));
        values.put("Fuel consumption", times(settings.fuelConsumption()));
        values.put("Refueling speed", settings.refuelingSpeed() == null ? null : settings.refuelingSpeed() + " l/s");
        values.put("Initial fuel", settings.initialFuel());
        values.put("Mandatory pit stops", settings.requiredPitStops() == null ? null : settings.requiredPitStops().toString());
        values.put("Available tyres", settings.availableTyres());
        values.put("Mandatory tyres", settings.mandatoryTyres());
        values.put("Start type", settings.startType().getLabel());
        values.put("Slipstream", settings.slipstream().getLabel());
        return values;
    }

    /** The label names what already depends on the settings of a race. */
    private List<RaceChoice> choices(List<Race> seasonRaces) {
        var ids = seasonRaces.stream().map(Race::getId).toList();
        var picked = picks.findSnapshotsByRaceIdIn(ids).stream().filter(pick -> pick.getLatestRevisionNumber() != null)
                .map(pick -> pick.getRace().getId()).collect(Collectors.toSet());
        var matches = seasonRaces.stream().map(Race::getMatch).filter(Objects::nonNull).map(Match::getId).distinct().toList();
        var posted = posts.findByPostTypeInAndMatchIdIn(List.of(DiscordPostType.SETTINGS, DiscordPostType.LOBBY_SETTINGS), matches).stream()
                .map(DiscordPost::getMatchId).collect(Collectors.toSet());
        return seasonRaces.stream().map(race -> {
            var marks = new ArrayList<String>();
            if (picked.contains(race.getId())) marks.add("pick");
            if (race.getMatch() != null && posted.contains(race.getMatch().getId())) marks.add("settings posted");
            if (WalkoverScoring.isWalkover(race)) marks.add("walkover");
            else if (!race.getResults().isEmpty()) marks.add("results");
            return new RaceChoice(race.getId(), label(race) + (marks.isEmpty() ? "" : " (" + String.join(", ", marks) + ")"));
        }).toList();
    }

    private static void add(List<Field> fields, List<String> open, String label, String value, String reason) {
        if (value != null) fields.add(new Field(label, value));
        else open.add(reason == null ? label : label + ": " + reason);
    }

    private static String times(Integer factor) { return factor == null ? null : factor + "x"; }

    private static String weather(String stored) {
        if (stored == null) return null;
        for (var preset : WeatherPreset.values()) {
            if (stored.equals("Preset " + preset.name())) return stored + " (" + preset.getDescription() + ")";
        }
        return stored;
    }

    private static Car car(Season season, String tab) {
        String withoutCategory = tab.replaceFirst("\\s*\\([^()]*\\)\\s*$", "");
        for (String name : List.of(tab, withoutCategory)) {
            for (Function<Car, String> spelling : List.<Function<Car, String>>of(car -> car.getManufacturer() + " " + car.getName(), Car::getName)) {
                var car = one(season.getCars(), spelling, name);
                if (car != null) return car;
            }
        }
        return null;
    }

    /** The only entry of that name. "Layout" is filler in every sheet, "Full Course" only where no name has it. */
    private static <T> T one(Collection<T> pool, Function<T, String> name, String wanted) {
        if (wanted == null) return null;
        var exact = pool.stream().filter(entry -> name.apply(entry).equalsIgnoreCase(wanted)).toList();
        if (exact.size() == 1) return exact.getFirst();
        for (String spelling : List.of(wanted, wanted.replaceFirst("(?i)\\bfull course\\b", ""))) {
            var hits = pool.stream().filter(entry -> nameKey(name.apply(entry)).equals(nameKey(spelling))).toList();
            if (hits.size() == 1) return hits.getFirst();
            if (hits.size() > 1) return null;
        }
        return null;
    }

    private static String nameKey(String name) { return LobbySheet.key(name.replaceAll("(?i)\\blayout\\b", "")); }

    private static Target raceFor(Season season, List<Race> seasonRaces, LobbySheet sheet, int raceTabs) {
        var none = new Target(null, "The room name does not lead to exactly one race of this season. Choose the race yourself.");
        var room = sheet.room();
        if (room == null || room.year() != season.getYear()) return none;
        int tab = number(RACE_TAB, sheet.tab());
        int named = number(RACE_SUFFIX, room.matchday());
        if (tab > 0 && named > 0 && tab != named) {
            return new Target(null, "The tab names race " + tab + " and the room name race " + named + ". Choose the race yourself.");
        }
        var teams = Set.copyOf(List.of(LobbySheet.key(room.home()), LobbySheet.key(room.away())));
        var ofTeams = seasonRaces.stream().filter(race -> Stream.of(race.getHomeTeam(), race.getAwayTeam())
                .map(team -> LobbySheet.key(team.getShortName())).collect(Collectors.toSet()).equals(teams)).toList();
        var pairings = pairings(ofTeams, race -> LobbySheet.key(race.getMatchday().getLabel()).equals(LobbySheet.key(room.matchday())));
        boolean numberedMatchday = named > 0 && !pairings.isEmpty();
        if (pairings.isEmpty()) pairings = pairings(ofTeams, race -> stage(race.getMatchday().getLabel()).equals(stage(room.matchday())));
        if (pairings.isEmpty()) pairings = pairings(ofTeams, race -> LobbyRoomStage.names(stage(room.matchday()), race));
        if (pairings.size() != 1) return none;
        var legs = TieBreakRule.ordered(pairings.values().iterator().next());
        // The number in the name of a matchday tells which matchday it is, not which of several races on it.
        int stated = numberedMatchday ? tab : Math.max(tab, named);
        int leg = legs.size() == 1 && (numberedMatchday || stated == 0 && raceTabs == 1) ? 1 : stated;
        if (leg < 1 || leg > legs.size()) return none;
        var starts = legs.stream().map(Race::getDateTime).filter(Objects::nonNull).distinct().count();
        if (legs.size() > 1 && starts < legs.size()) {
            return new Target(null, "The races of this match have no different start times, so their order is open. Choose the race yourself.");
        }
        var race = legs.get(leg - 1);
        int labelled = number(RACE_SUFFIX, race.getMatchday().getLabel());
        return labelled > 0 && labelled != Math.max(tab, named) ? none : new Target(race.getId(), null);
    }

    /**
     * The matchday without the number of the race. A range of places counts by its first place alone, because its end and the number of
     * the match follow the teams of the bracket and an older sheet keeps the former name.
     */
    private static String stage(String matchday) {
        return LobbySheet.key(RACE_SUFFIX.matcher(matchday).replaceFirst("").replaceFirst("(?i)^\\s*Places (\\d+)-\\d+\\b.*", "Places $1-"));
    }

    private static Map<UUID, List<Race>> pairings(List<Race> races, Predicate<Race> fits) {
        return races.stream().filter(fits).collect(Collectors.groupingBy(LobbySettingsImportService::pairing));
    }

    /** The race number a text states, or 0. */
    private static int number(Pattern pattern, String text) {
        var number = pattern.matcher(text);
        return number.find() ? Integer.parseInt(number.group(1)) : 0;
    }

    private static UUID pairing(Race race) {
        return race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getId() : race.getMatch().getId();
    }

    private Season season(UUID id) { return seasons.findById(id).orElseThrow(() -> new EntityNotFoundException("Season", id)); }

    private List<Race> seasonRaces(UUID seasonId) {
        return races.findByMatchdaySeasonId(seasonId).stream()
                .filter(LobbySettingsImportService::isPaired)
                .sorted(Comparator.comparing((Race race) -> race.getMatchday().getSortIndex())
                        .thenComparing(race -> pairing(race).toString()).thenComparing(TieBreakRule.LEG_ORDER)).toList();
    }

    private static boolean isPaired(Race race) {
        return race.getHomeTeam() != null && race.getAwayTeam() != null && !race.isBye()
                && (race.getMatch() != null || race.getPlayoffMatchup() != null);
    }

    private static String label(Race race) {
        String number = RaceNumbering.label(race);
        return race.getMatchday().getLabel() + " · " + (race.getHomeTeam() == null ? "?" : race.getHomeTeam().getShortName()) + " vs "
                + (race.getAwayTeam() == null ? "?" : race.getAwayTeam().getShortName()) + (number == null ? "" : " · " + number);
    }

    /** The race tabs of a spreadsheet; a separate qualifying lobby has no place in the race settings. */
    private List<LobbySheet> read(String spreadsheetId) throws GoogleApiException {
        var names = sheets.getSheetNames(spreadsheetId).stream().filter(name -> !name.toLowerCase(Locale.ROOT).contains("quali")).toList();
        var tabs = new ArrayList<LobbySheet>();
        if (names.isEmpty()) return tabs;
        var contents = sheets.readColumns(spreadsheetId, names, "A:B");
        for (int i = 0; i < names.size(); i++) {
            var sheet = LobbySheet.parse(names.get(i), contents.get(i));
            if (sheet != null) tabs.add(sheet);
        }
        return tabs;
    }

    private static List<String> links(String text) {
        var links = (text == null ? "" : text).lines().map(String::strip).filter(line -> !line.isEmpty()).distinct().toList();
        if (links.isEmpty()) throw new BusinessRuleException("Enter at least one Google Sheet link");
        if (links.size() > MAX_SHEETS) throw new BusinessRuleException("Enter at most " + MAX_SHEETS + " links at once");
        return links;
    }
}
