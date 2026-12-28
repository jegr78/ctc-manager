package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.incidents.PublicIncidentCase;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.service.IncidentPublicReadService;
import org.ctc.domain.service.RecordedIncidentPublicReadService;
import org.ctc.sitegen.model.GenerationContext;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

@Service
@RequiredArgsConstructor
public class IncidentPageGenerator {
    /** By matchday, whose name decides between equal positions, and match; within a match the recorded incidents by number, then the Discord cases. */
    private static final Comparator<PublicIncidentView> ORDER = Comparator.comparingInt(PublicIncidentView::matchdayOrder)
            .thenComparing(PublicIncidentView::matchdayLabel).thenComparing(item -> item.match().name()).thenComparing(item -> item.match().id())
            .thenComparing(PublicIncidentView::number, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(PublicIncidentView::reference);

    private final IncidentPublicReadService incidents;
    private final RecordedIncidentPublicReadService recordedIncidents;
    private final MatchdayTitles titles;
    private final TemplateWriter writer;
    private final MatchdayRepository matchdays;

    public void generate(GenerationContext generation, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = generation.season();
        var reports = incidents.forSeason(season.getId());
        var matches = recordedIncidents.matchesOfReports(reports.stream().map(PublicIncidentCase::id).toList());
        var cases = Stream.concat(reports.stream().map(report -> PublicIncidentView.of(report, matches.get(report.id()))),
                recordedIncidents.forSeason(season.getId()).stream().map(PublicIncidentView::of)).sorted(ORDER).toList();
        var files = new java.util.HashMap<UUID, String>();
        var titleById = new java.util.HashMap<UUID, String>();
        matchdays.findWithPhaseAndGroupByPhaseSeasonId(season.getId()).forEach(day -> {
            files.put(day.getId(), SiteAddresses.matchday(day.getId()));
            titleById.put(day.getId(), titles.matchdayTitle(day));
        });
        var days = new LinkedHashMap<UUID, List<PublicIncidentView>>();
        cases.forEach(item -> days.computeIfAbsent(item.matchdayId(), id -> new java.util.ArrayList<>()).add(item));
        var groups = days.entrySet().stream().map(entry -> {
            var first = entry.getValue().getFirst();
            return new MatchdayCases("matchday-" + entry.getKey(), titleById.getOrDefault(entry.getKey(), first.matchdayLabel()),
                    files.get(entry.getKey()), entry.getValue());
        }).toList();
        var context = new Context(Locale.ENGLISH);
        context.setVariable("season", season);
        context.setVariable("incidentGroups", groups);
        context.setVariable("caseCount", cases.size());
        context.setVariable("currentPage", "incidents");
        context.setVariable("seasonName", season.title());
        context.setVariable("hasPlayoff", generation.hasPlayoff());
        context.setVariable("breadcrumbCurrent", "Incidents & rulings");
        context.setVariable("pageTitle", "Incidents & rulings — " + season.title());
        var directory = generation.directory();
        Files.createDirectories(directory);
        writer.write("site/incidents", context, directory.resolve("incidents.html"), generation.outPath(),
                generation.activeSeasonId(), generation.activeSeasonName());
        result.incrementPages();
    }

    public record MatchdayCases(String anchor, String label, String href, List<PublicIncidentView> cases) {
        public MatchdayCases { cases = List.copyOf(cases); }
    }
}
