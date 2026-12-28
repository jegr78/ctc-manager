package org.ctc.sitegen;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.incidents.PublicIncidentCase;
import org.ctc.domain.model.Season;
import org.ctc.domain.service.IncidentPublicReadService;
import org.ctc.sitegen.model.GenerationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.thymeleaf.context.Context;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IncidentPageGeneratorTest {
    @TempDir Path out;
    final IncidentPublicReadService reads = mock(IncidentPublicReadService.class);
    final org.ctc.domain.service.RecordedIncidentPublicReadService recorded = mock(org.ctc.domain.service.RecordedIncidentPublicReadService.class);
    final TemplateWriter writer = mock(TemplateWriter.class);
    final MatchdayTitles titles = new MatchdayTitles();
    final MatchdayRepository matchdays = mock(MatchdayRepository.class);
    final IncidentPageGenerator generator = new IncidentPageGenerator(reads, recorded, titles, writer, matchdays);

    @Test
    void givenPublicCases_whenGenerating_thenGroupByOwningMatchdayAndLinkToItsActualPage() throws Exception {
        var season = new Season();season.setId(UUID.randomUUID());season.setName("Test publication");season.setYear(2027);season.setNumber(1);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var regular = new SeasonPhase(season, PhaseType.REGULAR, PhaseLayout.GROUPS, 0);
        var round1 = new Matchday(regular, "Round 1", 1);
        round1.setGroup(new SeasonPhaseGroup(regular, "Group A", 0));
        round1.setId(first);
        when(matchdays.findWithPhaseAndGroupByPhaseSeasonId(season.getId())).thenReturn(List.of(round1));
        when(reads.forSeason(season.getId())).thenReturn(List.of(item(second, "Round 2", 2), item(first, "Round 1", 1), item(first, "Round 1", 1)));
        var ctx = new GenerationContext(out, season, "active", "Active season", false);
        var result = new SiteGeneratorService.GenerationResult();

        generator.generate(ctx, result);

        var rendered = ArgumentCaptor.forClass(Context.class);
        verify(writer).write(eq("site/incidents"), rendered.capture(), eq(out.resolve("season/" + season.getId() + "/incidents.html")), eq(out), eq("active"), eq("Active season"));
        var groups = (List<IncidentPageGenerator.MatchdayCases>) rendered.getValue().getVariable("incidentGroups");
        assertThat(groups).extracting(IncidentPageGenerator.MatchdayCases::label).containsExactly("Round 1 · Group A", "Round 2");
        assertThat(groups.getFirst().cases()).hasSize(2);
        assertThat(groups.getFirst().href()).isEqualTo("matchday/" + first + ".html");
        assertThat(rendered.getValue().getVariable("caseCount")).isEqualTo(3);
        assertThat(result.getPagesGenerated()).isEqualTo(1);
    }

    @Test
    void givenDiscordAndRecordedCasesOfTwoMatches_whenGenerating_thenEachMatchListsItsNumbersBeforeItsDiscordCases() throws Exception {
        // given
        var season = new Season();season.setId(UUID.randomUUID());season.setName("Test order");season.setYear(2027);season.setNumber(1);
        UUID day = UUID.randomUUID();
        var alpha = new org.ctc.domain.incidents.PairingKey(UUID.randomUUID(), "T-ALF vs T-BRV");
        var delta = new org.ctc.domain.incidents.PairingKey(UUID.randomUUID(), "T-DEL vs T-ECH");
        var discord = item(day, "Round 1", 1);
        when(reads.forSeason(season.getId())).thenReturn(List.of(discord));
        when(recorded.matchesOfReports(List.of(discord.id()))).thenReturn(java.util.Map.of(discord.id(), alpha));
        when(recorded.forSeason(season.getId())).thenReturn(List.of(recorded(day, delta, 1), recorded(day, alpha, 10), recorded(day, alpha, 2)));

        // when
        generator.generate(new GenerationContext(out, season, "", "", false), new SiteGeneratorService.GenerationResult());

        // then
        var rendered = ArgumentCaptor.forClass(Context.class);
        verify(writer).write(eq("site/incidents"), rendered.capture(), any(), any(), any(), any());
        var groups = (List<IncidentPageGenerator.MatchdayCases>) rendered.getValue().getVariable("incidentGroups");
        assertThat(groups).singleElement().satisfies(group -> assertThat(group.cases()).extracting(PublicIncidentView::reference)
                .containsExactly("Incident 2", "Incident 10", "INC-TEST", "Incident 1"));
        assertThat(rendered.getValue().getVariable("caseCount")).isEqualTo(4);
    }

    @Test
    void givenMatchdaysWithOneSortIndex_whenGenerating_thenTheirNamesDecideBeforeTheTeams() throws Exception {
        // given
        var season = new Season();season.setId(UUID.randomUUID());season.setName("Test order");season.setYear(2027);season.setNumber(1);
        var second = item(UUID.randomUUID(), "Semifinal 2 - Race 1", 101);
        var first = item(UUID.randomUUID(), "Semifinal 1 - Race 1", 101);
        when(reads.forSeason(season.getId())).thenReturn(List.of(second, first));
        when(recorded.matchesOfReports(any())).thenReturn(java.util.Map.of(second.id(), new org.ctc.domain.incidents.PairingKey(UUID.randomUUID(), "T-ALF vs T-BRV"),
                first.id(), new org.ctc.domain.incidents.PairingKey(UUID.randomUUID(), "T-DEL vs T-ECH")));

        // when
        generator.generate(new GenerationContext(out, season, "", "", false), new SiteGeneratorService.GenerationResult());

        // then
        var rendered = ArgumentCaptor.forClass(Context.class);
        verify(writer).write(eq("site/incidents"), rendered.capture(), any(), any(), any(), any());
        assertThat((List<IncidentPageGenerator.MatchdayCases>) rendered.getValue().getVariable("incidentGroups"))
                .extracting(IncidentPageGenerator.MatchdayCases::label).containsExactly("Semifinal 1 - Race 1", "Semifinal 2 - Race 1");
    }

    private static org.ctc.domain.incidents.PublicRecordedIncident recorded(UUID day, org.ctc.domain.incidents.PairingKey match, int number) {
        return new org.ctc.domain.incidents.PublicRecordedIncident(UUID.randomUUID(), number, match, day, "Round 1", 1, match.name(), null, null, null, null,
                "Report", null, "Verdict", null, List.of());
    }

    private PublicIncidentCase item(UUID day, String label, int order) {
        return new PublicIncidentCase(UUID.randomUUID(), "INC-TEST", day, label, order, "T-ALF vs T-BRV", "Leg 1", "Test Alpha",
                "Alpha 1 / Bravo 3", "00:13.500", "Report", "Replay", "Final verdict", 1, Instant.parse("2026-11-08T15:00:00Z"));
    }
}
