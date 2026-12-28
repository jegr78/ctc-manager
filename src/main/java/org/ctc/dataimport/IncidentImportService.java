package org.ctc.dataimport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.service.RecordedIncidentService;
import org.ctc.domain.service.ScoreWriteLockService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Imports recorded incidents from a JSON file. It stores all entries or none, and a known reference updates its incident. */
@Slf4j
@Service
@RequiredArgsConstructor
public class IncidentImportService {

    private static final Pattern VERSUS = Pattern.compile("\\s+vs?\\.?\\s+", Pattern.CASE_INSENSITIVE);

    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final DateTimeFormatter START = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);
    private static final int SUMMARY = 120;

    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RecordedIncidentRepository incidents;
    private final RecordedIncidentService service;
    private final ScoreWriteLockService locks;

    /** One entry as it would be stored; {@code race} is null while a problem keeps it from a race. */
    public record Row(int position, String season, String matchday, String match, String race, Integer number, String reference, boolean decided,
                      List<String> summary, String action, List<String> changes, List<String> problems) {
        public Row { summary = List.copyOf(summary); changes = List.copyOf(changes); problems = List.copyOf(problems); }
    }

    /** {@code fingerprint} names this result, so a changed one is shown again before it is stored. */
    public record Preview(List<Row> rows, String fingerprint) {
        public Preview { rows = List.copyOf(rows); }
        public long problems() { return rows.stream().filter(row -> !row.problems().isEmpty()).count(); }
        public long added() { return count("New"); }
        public long updated() { return count("Update"); }
        public long unchanged() { return count("Unchanged"); }
        private long count(String action) { return rows.stream().filter(row -> action.equals(row.action())).count(); }
    }

    /** {@code stored} is false when a problem or a change since the preview stopped the import. */
    public record Result(boolean stored, Preview preview) { }

    private record Plan(IncidentImportFile.Entry entry, Race race, UUID teamId, RecordedIncident incident, Integer number, Row row) { }

    /** An entry with what the league knows about it, before it has its number. */
    private record Mapped(IncidentImportFile.Entry entry, Season season, Race race, UUID teamId, RecordedIncident incident, List<String> problems) {
        UUID pairing() { return race == null ? null : PairingKey.of(race).id(); }

        /** The stored number, while the incident stays in its match. */
        Integer keptNumber() {
            return incident != null && race != null && PairingKey.of(incident.getRace()).id().equals(pairing()) ? incident.getCaseNumber() : null;
        }
    }

    @Transactional(readOnly = true)
    public Preview preview(String json) {
        return previewOf(plan(IncidentImportFile.read(json)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result store(String json, String fingerprint) {
        var entries = IncidentImportFile.read(json);
        locks.lockAllSeasons();
        var plans = plan(entries);
        var preview = previewOf(plans);
        if (preview.problems() > 0 || !preview.fingerprint().equals(fingerprint)) return new Result(false, preview);
        service.releaseNumbers(plans.stream().filter(plan -> plan.incident() != null)
                .filter(plan -> !Objects.equals(plan.number(), plan.incident().getCaseNumber()) || !plan.race().getId().equals(plan.incident().getRace().getId()))
                .map(Plan::incident).toList());
        for (var plan : plans) {
            if (plan.row().action().equals("Unchanged")) continue;
            var incident = plan.incident() == null ? new RecordedIncident() : plan.incident();
            incident.setExternalReference(plan.entry().reference());
            service.store(incident, plan.race(), plan.teamId(), plan.number(), plan.entry().values());
        }
        log.info("Imported recorded incidents: {} new, {} updated, {} unchanged", preview.added(), preview.updated(), preview.unchanged());
        return new Result(true, preview);
    }

    private List<Plan> plan(List<IncidentImportFile.Entry> entries) {
        var allSeasons = seasons.findAll();
        var stored = new StoredIncidents(incidents.findAll(), entries);
        var racesBySeason = new HashMap<UUID, List<Race>>();
        var references = new HashSet<String>();
        var mapped = new ArrayList<Mapped>();
        for (var entry : entries) {
            var problems = new ArrayList<>(entry.problems());
            if (entry.reference() != null && !references.add(key(entry.reference()))) {
                problems.add("Another entry has the same reference. Give each its own \"reference\"");
            }
            var season = season(allSeasons, entry, problems);
            var race = season == null ? null : race(racesBySeason.computeIfAbsent(season.getId(), races::findByMatchdaySeasonId), entry, problems);
            var teamId = race == null ? null : reportingTeam(race, entry, problems);
            mapped.add(new Mapped(entry, season, race, teamId, stored.of(entry, problems), problems));
        }
        var numbers = numbers(mapped, stored);
        var plans = new ArrayList<Plan>();
        for (var item : mapped) {
            Integer number = numbers.get(item);
            plans.add(new Plan(item.entry(), item.race(), item.teamId(), item.incident(), number, row(plans.size() + 1, item, number)));
        }
        return plans;
    }

    /**
     * The number of every entry with a race: the one of the file, else the stored one, else the next of the match. A number that
     * another incident has becomes a problem of the entry that names it.
     */
    private static Map<Mapped, Integer> numbers(List<Mapped> mapped, StoredIncidents stored) {
        var numbers = new IdentityHashMap<Mapped, Integer>();
        var taken = stored.numbersOutsideTheFile();
        for (var item : mapped) {
            if (item.race() == null || item.entry().number() != null || item.keptNumber() == null) continue;
            numbers.put(item, item.keptNumber());
            taken.computeIfAbsent(item.pairing(), id -> new TreeSet<>()).add(item.keptNumber());
        }
        for (var item : mapped) {
            if (item.race() == null || item.entry().number() == null) continue;
            numbers.put(item, item.entry().number());
            if (!taken.computeIfAbsent(item.pairing(), id -> new TreeSet<>()).add(item.entry().number())) {
                item.problems().add("Another incident of this match has the number " + item.entry().number());
            }
        }
        for (var item : mapped) {
            if (item.race() == null || numbers.containsKey(item)) continue;
            var used = taken.computeIfAbsent(item.pairing(), id -> new TreeSet<>());
            Integer next = RecordedIncidentValues.nextNumber(used);
            if (next == null) {
                item.problems().add(RecordedIncidentValues.NO_NUMBER);
                continue;
            }
            used.add(next);
            numbers.put(item, next);
        }
        return numbers;
    }

    /** The recorded incidents by reference and source link; each belongs to at most one entry. */
    private static final class StoredIncidents {
        private final List<RecordedIncident> all;
        private final Map<String, RecordedIncident> byReference = new HashMap<>();
        private final Map<String, List<RecordedIncident>> bySource = new HashMap<>();
        private final Set<UUID> claimed = new HashSet<>();

        StoredIncidents(List<RecordedIncident> all, List<IncidentImportFile.Entry> entries) {
            this.all = all;
            for (var incident : all) {
                if (incident.getExternalReference() != null) byReference.put(key(incident.getExternalReference()), incident);
                if (incident.getSourceUrl() != null) bySource.computeIfAbsent(incident.getSourceUrl(), source -> new ArrayList<>()).add(incident);
            }
            for (var entry : entries) {
                var incident = entry.reference() == null ? null : byReference.get(key(entry.reference()));
                if (incident != null) claimed.add(incident.getId());
            }
        }

        /** The incident with the reference, else one with the source link that has no reference of its own yet. */
        RecordedIncident of(IncidentImportFile.Entry entry, List<String> problems) {
            var known = entry.reference() == null ? null : byReference.get(key(entry.reference()));
            if (known != null || entry.values() == null || entry.values().sourceUrl() == null) return known;
            String source = entry.values().sourceUrl();
            var sharing = bySource.getOrDefault(source, List.of());
            var free = sharing.stream().filter(incident -> incident.getExternalReference() == null || key(incident.getExternalReference()).equals(key(source)))
                    .filter(incident -> !claimed.contains(incident.getId())).findFirst().orElse(null);
            if (free != null) {
                claimed.add(free.getId());
                return free;
            }
            sharing.stream().map(RecordedIncident::getExternalReference).filter(reference -> reference != null && !key(reference).equals(key(source))).findFirst()
                    .ifPresent(reference -> problems.add("The source link belongs to the incident with the reference \"" + reference
                            + "\". Use that reference, or add an ending such as #2 to the link"));
            return null;
        }

        Map<UUID, TreeSet<Integer>> numbersOutsideTheFile() {
            var numbers = new HashMap<UUID, TreeSet<Integer>>();
            all.stream().filter(incident -> !claimed.contains(incident.getId())).forEach(incident ->
                    numbers.computeIfAbsent(PairingKey.of(incident.getRace()).id(), id -> new TreeSet<>()).add(incident.getCaseNumber()));
            return numbers;
        }
    }

    private static Season season(List<Season> all, IncidentImportFile.Entry entry, List<String> problems) {
        if (blank(entry.season())) return null;
        String wanted = key(entry.season());
        var found = all.stream().filter(season -> Stream.of(season.getDisplayLabel(), season.title(), season.getName()).anyMatch(name -> key(name).equals(wanted))).toList();
        if (found.size() == 1) return found.getFirst();
        problems.add(found.isEmpty() ? "No season has this name" : "Several seasons have this name. Use the label of the season list, such as \""
                + found.getFirst().getDisplayLabel() + "\"");
        return null;
    }

    private static Race race(List<Race> all, IncidentImportFile.Entry entry, List<String> problems) {
        if (blank(entry.matchday()) || blank(entry.match())) return null;
        String day = key(entry.matchday());
        var ofMatchday = all.stream().filter(RecordedIncidentService::isRecordable).filter(race -> key(race.getMatchday().getLabel()).equals(day)
                || race.getPlayoffMatchup() != null && key(race.getPlayoffMatchup().getRound().getLabel()).equals(day)).toList();
        if (ofMatchday.isEmpty()) {
            problems.add("The season has no matchday or playoff round with this name and a race");
            return null;
        }
        String[] sides = VERSUS.split(entry.match().strip());
        var found = sides.length != 2 ? List.<Race>of() : ofMatchday.stream().filter(race -> plays(race, sides[0], sides[1]) || plays(race, sides[1], sides[0])).toList();
        if (found.isEmpty()) {
            problems.add("No such match there. Matches: " + ofMatchday.stream().map(race -> PairingKey.of(race).name()).distinct().sorted().collect(Collectors.joining(", ")));
            return null;
        }
        if (found.stream().map(race -> PairingKey.of(race).id()).distinct().count() > 1) {
            problems.add("Several matches of these teams fit. Use the exact name of the matchday");
            return null;
        }
        var numbered = entry.race() == null ? found : found.stream().filter(race -> number(all, race) == entry.race()).toList();
        if (numbered.size() == 1) return numbered.getFirst();
        problems.add(numbered.isEmpty() ? "The match has no race " + entry.race() + " there" : "The match has " + found.size() + " races. Give \"race\": 1 or a higher number");
        return null;
    }

    private static int number(List<Race> all, Race race) {
        var pairing = PairingKey.of(race).id();
        return TieBreakRule.legNumber(all.stream().filter(other -> PairingKey.of(other).id().equals(pairing)).toList(), race);
    }

    private static boolean plays(Race race, String home, String away) {
        return isNamed(race.getHomeTeam(), home) && isNamed(race.getAwayTeam(), away);
    }

    private static boolean isNamed(Team team, String name) {
        return key(team.getShortName()).equals(key(name)) || key(team.getName()).equals(key(name));
    }

    /** The team of the race with this name, or the only one whose parent team has it. */
    private static UUID reportingTeam(Race race, IncidentImportFile.Entry entry, List<String> problems) {
        if (blank(entry.reportingTeam())) return null;
        var teams = List.of(race.getHomeTeam(), race.getAwayTeam());
        var found = teams.stream().filter(team -> isNamed(team, entry.reportingTeam())).toList();
        if (found.isEmpty()) found = teams.stream().filter(team -> isNamed(team.getParentOrSelf(), entry.reportingTeam())).toList();
        if (found.size() == 1) return found.getFirst().getId();
        problems.add("The reporting team is not exactly one of the two teams of this match");
        return null;
    }

    private static Row row(int position, Mapped item, Integer number) {
        var entry = item.entry();
        var race = item.race();
        var incident = item.incident();
        var values = entry.values();
        var changes = incident == null || race == null || values == null ? List.<String>of() : changes(item, number);
        String action = !item.problems().isEmpty() ? "Problem" : incident == null ? "New" : changes.isEmpty() ? "Unchanged" : "Update";
        return new Row(position, item.season() == null ? entry.season() : item.season().getDisplayLabel(), race == null ? entry.matchday() : race.getMatchday().getLabel(),
                race == null ? entry.match() : PairingKey.of(race).name(), race == null ? null : raceName(race), number, entry.reference(),
                values != null && values.decision() != null, values == null ? List.of() : summary(values), action, changes, item.problems());
    }

    /** What shows whether the text belongs to the race. */
    private static List<String> summary(RecordedIncidentValues values) {
        var lines = new ArrayList<String>();
        if (values.involvedDrivers() != null) lines.add("Drivers: " + values.involvedDrivers().replace("\n", ", "));
        if (values.location() != null) lines.add("Location: " + values.location());
        lines.add("Description: " + shortened(values.description()));
        if (values.decision() != null) lines.add("Decision: " + shortened(values.decision()));
        return lines;
    }

    private static String shortened(String text) {
        String line = text.replaceAll("\\s+", " ");
        return line.codePointCount(0, line.length()) <= SUMMARY ? line : line.substring(0, line.offsetByCodePoints(0, SUMMARY)) + "…";
    }

    private static String raceName(Race race) {
        String track = race.getTrack() == null ? null : race.getTrack().getName();
        String start = race.getDateTime() == null ? "no start time" : START.format(race.getDateTime());
        return Stream.of(RaceNumbering.label(race), track, start).filter(Objects::nonNull).collect(Collectors.joining(" · "));
    }

    /** The fields an update replaces; a value that goes away is marked. */
    private static List<String> changes(Mapped item, Integer number) {
        var incident = item.incident();
        var values = item.entry().values();
        var fields = new LinkedHashMap<String, Object[]>();
        fields.put("Race", new Object[]{incident.getRace().getId(), item.race().getId()});
        fields.put("Number", new Object[]{incident.getCaseNumber(), number});
        fields.put("Reporting team", new Object[]{incident.getReportingTeam() == null ? null : incident.getReportingTeam().getId(), item.teamId()});
        fields.put("Location", new Object[]{incident.getLocation(), values.location()});
        boolean sameDrivers = RecordedIncidentValues.sameDrivers(incident.getInvolvedDrivers(), values.involvedDrivers());
        fields.put("Drivers", new Object[]{incident.getInvolvedDrivers(), sameDrivers ? incident.getInvolvedDrivers() : values.involvedDrivers()});
        fields.put("Description", new Object[]{incident.getDescription(), values.description()});
        fields.put("Analysis", new Object[]{incident.getAnalysis(), values.analysis()});
        fields.put("Decision", new Object[]{incident.getDecision(), values.decision()});
        fields.put("Decision date", new Object[]{incident.getDecisionDate(), values.decisionDate()});
        fields.put("Evidence", new Object[]{incident.getEvidenceLinks(), values.evidenceLinks()});
        fields.put("Source", new Object[]{incident.getSourceUrl(), values.sourceUrl()});
        fields.put("Reference", new Object[]{incident.getExternalReference(), item.entry().reference()});
        return fields.entrySet().stream().filter(field -> !Objects.equals(field.getValue()[0], field.getValue()[1]))
                .map(field -> field.getKey() + (field.getValue()[1] == null ? " (removed)" : "")).toList();
    }

    private static Preview previewOf(List<Plan> plans) {
        var text = new StringBuilder();
        for (var plan : plans) {
            text.append(plan.race() == null ? "-" : plan.race().getId()).append('|').append(plan.incident() == null ? "-" : plan.incident().getId())
                    .append('|').append(plan.row()).append('|').append(plan.incident() == null ? "-" : stored(plan.incident())).append(';');
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return new Preview(plans.stream().map(Plan::row).toList(), HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Required SHA-256 is unavailable", impossible);
        }
    }

    /** Every stored value that an update could overwrite, so that an edit since the preview is noticed. */
    private static List<Object> stored(RecordedIncident incident) {
        return Arrays.asList(incident.getRace().getId(), incident.getCaseNumber(), incident.getReportingTeam() == null ? null : incident.getReportingTeam().getId(),
                incident.getLocation(), incident.getInvolvedDrivers(), incident.getDescription(), incident.getAnalysis(), incident.getDecision(),
                incident.getDecisionDate(), incident.getEvidenceLinks(), incident.getSourceUrl(), incident.getExternalReference());
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String key(String name) {
        return SPACES.matcher(name.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }
}
