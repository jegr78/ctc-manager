package org.ctc.admin.service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.RecordedIncidentForm;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.IncidentReport;
import org.ctc.domain.model.IncidentReportState;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.IncidentReportRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.ctc.domain.service.RecordedIncidentService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the incidents section of the race and match pages and the form of a recorded incident. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecordedIncidentAdminService {

    private static final int SUMMARY = 160;

    private final RecordedIncidentRepository incidents;
    private final IncidentReportRepository reports;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final RecordedIncidentService service;

    public record Row(UUID id, int number, String race, boolean decided, String reportingTeam, List<String> drivers, String location, String summary) {
        public Row { drivers = List.copyOf(drivers); }
    }

    /** {@code detail} names the race, when the match has several, and the state. */
    public record DiscordCase(UUID id, String reference, String detail) { }

    /** {@code addRaceId} is the race a new incident starts with, or null when no race has two teams. */
    public record Section(UUID addRaceId, List<Row> recorded, List<DiscordCase> discord) {
        public Section { recorded = List.copyOf(recorded); discord = List.copyOf(discord); }
        public int count() { return recorded.size() + discord.size(); }
    }

    public record Choice(UUID id, String label) { }

    public record FormPage(UUID incidentId, Integer number, Race race, String pairing, String matchday, String backPath, String backLabel,
                           List<Choice> races, List<Choice> teams, List<String> drivers, int recorded, Integer nextNumber) {
        public FormPage { races = List.copyOf(races); teams = List.copyOf(teams); drivers = List.copyOf(drivers); }
    }

    public Section forRace(UUID raceId) {
        return section(races.findById(raceId).stream().toList());
    }

    public Section forMatch(UUID matchId) {
        return section(TieBreakRule.ordered(races.findByMatchId(matchId)));
    }

    public Section forMatchup(UUID matchupId) {
        return section(TieBreakRule.ordered(races.findByPlayoffMatchupId(matchupId)));
    }

    private Section section(List<Race> shown) {
        var ids = shown.stream().map(Race::getId).toList();
        var recorded = incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(ids).stream().map(RecordedIncidentAdminService::row).toList();
        var discord = reports.findByRaceIdInOrderByCaseReferenceAsc(ids).stream().map(RecordedIncidentAdminService::discordCase).toList();
        var first = shown.stream().filter(RecordedIncidentService::isRecordable).map(Race::getId).findFirst().orElse(null);
        return new Section(first, recorded, discord);
    }

    public FormPage newPage(UUID raceId) {
        return page(races.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId)), null);
    }

    public FormPage editPage(UUID incidentId) {
        var incident = service.get(incidentId);
        return page(incident.getRace(), incident);
    }

    /** The form for the page; a new incident starts with the reporting team, when it belongs to the match. */
    public RecordedIncidentForm form(FormPage page, UUID reportingTeamId) {
        var form = form(page);
        if (page.teams().stream().anyMatch(team -> team.id().equals(reportingTeamId))) form.setReportingTeamId(reportingTeamId);
        return form;
    }

    public RecordedIncidentForm form(FormPage page) {
        var form = new RecordedIncidentForm();
        form.setRaceId(page.race().getId());
        if (page.incidentId() == null) {
            form.setNumber(page.nextNumber());
            form.setSuggestedNumber(page.nextNumber());
            return form;
        }
        var incident = service.get(page.incidentId());
        var drivers = RecordedIncidentValues.split(incident.getInvolvedDrivers());
        form.setReportingTeamId(incident.getReportingTeam() == null ? null : incident.getReportingTeam().getId());
        form.setNumber(incident.getCaseNumber());
        form.setLocation(incident.getLocation());
        form.setDrivers(new ArrayList<>(drivers.stream().filter(page.drivers()::contains).toList()));
        form.setInvolvedDrivers(String.join("\n", drivers.stream().filter(driver -> !page.drivers().contains(driver)).toList()));
        form.setDescription(incident.getDescription());
        form.setAnalysis(incident.getAnalysis());
        form.setDecision(incident.getDecision());
        form.setDecisionDate(incident.getDecisionDate());
        form.setEvidenceLinks(incident.getEvidenceLinks());
        form.setSourceUrl(incident.getSourceUrl());
        return form;
    }

    /** The page that lists all incidents of the race's match. */
    public String pathOf(Race race) {
        if (race.getPlayoffMatchup() != null) return "/admin/playoffs/matchup/" + race.getPlayoffMatchup().getId();
        return race.getMatch() == null ? "/admin/races/" + race.getId() : "/admin/matches/" + race.getMatch().getId();
    }

    private FormPage page(Race race, RecordedIncident incident) {
        var legs = service.racesOfPairing(race);
        var ids = legs.stream().map(Race::getId).toList();
        var drivers = lineups.findByRaceIdIn(ids).stream()
                .map(row -> (row.shownPsnId() + " · " + row.getTeam().getShortName()).replaceAll("\\p{Cntrl}", " ").strip())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        var teams = Stream.of(race.getHomeTeam(), race.getAwayTeam()).filter(java.util.Objects::nonNull)
                .map(team -> new Choice(team.getId(), team.getShortName() + " · " + team.getName())).toList();
        String home = race.getHomeTeam() == null ? "TBD" : race.getHomeTeam().getShortName();
        return new FormPage(incident == null ? null : incident.getId(), incident == null ? null : incident.getCaseNumber(), race,
                home + " vs " + race.awayLabel(), race.getMatchday().getLabel(), pathOf(race),
                race.getPlayoffMatchup() == null && race.getMatch() == null ? "Back to Race" : "Back to Match",
                legs.stream().map(leg -> new Choice(leg.getId(), raceName(leg))).toList(), teams, drivers,
                incidents.findByRaceIdInOrderByCaseNumberAscIdAsc(ids).size(), service.nextNumber(race));
    }

    private static Row row(RecordedIncident incident) {
        String text = incident.getDescription().replaceAll("\\s+", " ");
        if (text.length() > SUMMARY) text = text.substring(0, text.offsetByCodePoints(0, Math.min(SUMMARY, text.codePointCount(0, text.length())))) + "…";
        return new Row(incident.getId(), incident.getCaseNumber(), RaceNumbering.label(incident.getRace()), incident.isDecided(),
                incident.getReportingTeam() == null ? null : incident.getReportingTeam().getShortName(),
                RecordedIncidentValues.split(incident.getInvolvedDrivers()), incident.getLocation(), text);
    }

    private static DiscordCase discordCase(IncidentReport report) {
        String race = RaceNumbering.label(report.getRace());
        String state = report.getState() == IncidentReportState.ACTIVE ? "Active" : "Withdrawn";
        return new DiscordCase(report.getId(), report.getCaseReference(), race == null ? state : race + " · " + state);
    }

    private static String raceName(Race race) {
        String label = RaceNumbering.label(race);
        String track = race.getTrack() == null ? "Track not set" : race.getTrack().getName();
        return label == null ? track : label + " · " + track;
    }
}
