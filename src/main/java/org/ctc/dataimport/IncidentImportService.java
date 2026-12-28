package org.ctc.dataimport;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.incidents.PairingKey;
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

    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final RecordedIncidentRepository incidents;
    private final RecordedIncidentService service;
    private final ScoreWriteLockService locks;

    /** One entry as it would be stored; {@code race} is null while a problem keeps it from a race. */
    public record Row(int number, String season, String matchday, String match, String race, String reference, boolean decided,
                      String action, List<String> changes, List<String> problems) {
        public Row { changes = List.copyOf(changes); problems = List.copyOf(problems); }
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

    private record Plan(IncidentImportFile.Entry entry, Race race, UUID teamId, RecordedIncident incident, Row row) { }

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
        for (var plan : plans) {
            if (plan.row().action().equals("Unchanged")) continue;
            var incident = plan.incident() == null ? new RecordedIncident() : plan.incident();
            incident.setExternalReference(plan.entry().reference());
            service.store(incident, plan.race(), plan.teamId(), plan.entry().values());
        }
        log.info("Imported recorded incidents: {} new, {} updated, {} unchanged", preview.added(), preview.updated(), preview.unchanged());
        return new Result(true, preview);
    }

    private List<Plan> plan(List<IncidentImportFile.Entry> entries) {
        var allSeasons = seasons.findAll();
        var known = incidents.findAll();
        var racesBySeason = new HashMap<UUID, List<Race>>();
        var references = new HashSet<String>();
        var used = new HashSet<UUID>();
        known.stream().filter(incident -> entries.stream().anyMatch(entry -> sameReference(incident, entry))).map(RecordedIncident::getId).forEach(used::add);
        var plans = new ArrayList<Plan>();
        for (var entry : entries) {
            var problems = new ArrayList<>(entry.problems());
            if (entry.reference() != null && !references.add(key(entry.reference()))) {
                problems.add("Another entry has the same reference. Give each its own \"reference\"");
            }
            var season = season(allSeasons, entry, problems);
            var race = season == null ? null : race(racesBySeason.computeIfAbsent(season.getId(), races::findByMatchdaySeasonId), entry, problems);
            var teamId = race == null ? null : reportingTeam(race, entry, problems);
            var incident = known.stream().filter(stored -> sameReference(stored, entry)).findFirst()
                    .orElseGet(() -> recordedByHand(known, entry, used));
            plans.add(new Plan(entry, race, teamId, incident, row(plans.size() + 1, entry, season, race, teamId, incident, problems)));
        }
        return plans;
    }

    private static boolean sameReference(RecordedIncident incident, IncidentImportFile.Entry entry) {
        return entry.reference() != null && incident.getExternalReference() != null
                && key(entry.reference()).equals(key(incident.getExternalReference()));
    }

    /** An incident entered by hand with the same source counts as the entry, once. */
    private static RecordedIncident recordedByHand(List<RecordedIncident> known, IncidentImportFile.Entry entry, Set<UUID> used) {
        if (entry.values() == null || entry.values().sourceUrl() == null) return null;
        return known.stream().filter(incident -> incident.getExternalReference() == null && entry.values().sourceUrl().equals(incident.getSourceUrl()))
                .filter(incident -> used.add(incident.getId())).findFirst().orElse(null);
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

    private static Row row(int number, IncidentImportFile.Entry entry, Season season, Race race, UUID teamId, RecordedIncident incident, List<String> problems) {
        var changes = incident == null || race == null || entry.values() == null ? List.<String>of() : changes(entry, race, teamId, incident);
        String action = !problems.isEmpty() ? "Problem" : incident == null ? "New" : changes.isEmpty() ? "Unchanged" : "Update";
        return new Row(number, season == null ? entry.season() : season.getDisplayLabel(), race == null ? entry.matchday() : race.getMatchday().getLabel(),
                race == null ? entry.match() : PairingKey.of(race).name(), race == null ? null : raceName(race), entry.reference(),
                entry.values() != null && entry.values().decision() != null, action, changes, problems);
    }

    private static String raceName(Race race) {
        String track = race.getTrack() == null ? null : race.getTrack().getName();
        return Stream.of(RaceNumbering.label(race), track).filter(Objects::nonNull).collect(Collectors.collectingAndThen(Collectors.joining(" · "),
                name -> name.isEmpty() ? null : name));
    }

    /** The fields an update replaces; a value that goes away is marked. */
    private static List<String> changes(IncidentImportFile.Entry entry, Race race, UUID teamId, RecordedIncident incident) {
        var values = entry.values();
        var fields = new LinkedHashMap<String, Object[]>();
        fields.put("Race", new Object[]{incident.getRace().getId(), race.getId()});
        fields.put("Reporting team", new Object[]{incident.getReportingTeam() == null ? null : incident.getReportingTeam().getId(), teamId});
        fields.put("Location", new Object[]{incident.getLocation(), values.location()});
        fields.put("Drivers", new Object[]{incident.getInvolvedDrivers(), values.involvedDrivers()});
        fields.put("Description", new Object[]{incident.getDescription(), values.description()});
        fields.put("Analysis", new Object[]{incident.getAnalysis(), values.analysis()});
        fields.put("Decision", new Object[]{incident.getDecision(), values.decision()});
        fields.put("Decision date", new Object[]{incident.getDecisionDate(), values.decisionDate()});
        fields.put("Evidence", new Object[]{incident.getEvidenceLinks(), values.evidenceLinks()});
        fields.put("Source", new Object[]{incident.getSourceUrl(), values.sourceUrl()});
        fields.put("Reference", new Object[]{incident.getExternalReference(), entry.reference()});
        return fields.entrySet().stream().filter(field -> !Objects.equals(field.getValue()[0], field.getValue()[1]))
                .map(field -> field.getKey() + (field.getValue()[1] == null ? " (removed)" : "")).toList();
    }

    private static Preview previewOf(List<Plan> plans) {
        var text = new StringBuilder();
        for (var plan : plans) {
            text.append(plan.race() == null ? "-" : plan.race().getId()).append('|').append(plan.incident() == null ? "-" : plan.incident().getId())
                    .append('|').append(plan.row()).append(';');
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return new Preview(plans.stream().map(Plan::row).toList(), HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Required SHA-256 is unavailable", impossible);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String key(String name) {
        return name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
