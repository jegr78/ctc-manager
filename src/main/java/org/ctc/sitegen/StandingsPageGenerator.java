package org.ctc.sitegen;

import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.service.MatchdayPager;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.GroupSubTabView;
import org.ctc.sitegen.model.PhaseTabView;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/**
 * Helper bean for {@code site/standings.html} page generation.
 *
 * <p>Phase- and group-aware: generates {@code standings.html} (REGULAR-combined) plus per-phase
 * variants {@code standings-{phase}.html} (PLAYOFF skipped) plus per-group variants
 * {@code standings-{phase}-group-{groupId}.html} for GROUPS-layout phases.
 * Single-phase seasons render with no tab rows.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StandingsPageGenerator {

    private static final String ARIA_CONTROLS_ID = "main-content";

    private final TemplateWriter templateWriter;
    private final StandingsService standingsService;
    private final SeasonPhaseService seasonPhaseService;
    private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;
    private final PhaseTeamRepository phaseTeamRepository;

    public void generate(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var allPhases = seasonPhaseService.findAllPhases(season.getId());
        var regularPhase = allPhases.stream()
                .filter(p -> p.getPhaseType() == PhaseType.REGULAR)
                .findFirst()
                .orElseThrow();

        boolean showPhaseTabs = allPhases.size() >= 2;
        Path dir = ctx.directory();
        Files.createDirectories(dir);

        // 1) standings.html — REGULAR combined view
        writeStandingsFile(ctx, allPhases, regularPhase, /* groupId */ null,
                /* fileBaseName */ SiteAddresses.STANDINGS, /* isLegacyView */ true,
                showPhaseTabs, dir, result);

        // 2) Per-phase variants — REGULAR (and PLACEMENT, when present); skip PLAYOFF
        for (SeasonPhase phase : allPhases) {
            if (phase.isBracket()) {
                continue; // PLAYOFF tab links to playoff.html; no standings-playoff.html
            }
            String phaseFileBase = SiteAddresses.ofPhase(SiteAddresses.STANDINGS, phase.getPhaseType());

            // 2a) Per-phase combined (or LEAGUE) page: standings-{phase}.html
            writeStandingsFile(ctx, allPhases, phase, /* groupId */ null,
                    phaseFileBase, /* isLegacyView */ false,
                    showPhaseTabs, dir, result);
            writePastMatchdays(ctx, allPhases, phase, null, phaseFileBase, showPhaseTabs, dir, result);

            // 2b) Per-group variants for GROUPS-layout phases
            if (phase.getLayout() == PhaseLayout.GROUPS) {
                for (SeasonPhaseGroup group : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
                    String groupFileBase = SiteAddresses.ofGroup(SiteAddresses.STANDINGS, phase.getPhaseType(), group.getId());
                    writeStandingsFile(ctx, allPhases, phase, group.getId(),
                            groupFileBase, /* isLegacyView */ false,
                            showPhaseTabs, dir, result);
                    writePastMatchdays(ctx, allPhases, phase, group.getId(), groupFileBase, showPhaseTabs, dir, result);
                }
            }
        }
    }

    /**
     * One page per earlier matchday; the last matchday with results has the current table. The other matchdays a page
     * joins lead on to it.
     */
    private void writePastMatchdays(GenerationContext ctx, List<SeasonPhase> allPhases, SeasonPhase phase, UUID groupId,
                                    String fileBaseName, boolean showPhaseTabs, Path dir,
                                    SiteGeneratorService.GenerationResult result) throws IOException {
        for (var page : standingsService.matchdayPages(phase.getId(), groupId)) {
            if (page.current()) continue;
            writeStandingsFile(ctx, allPhases, phase, groupId, fileBaseName,
                    groupId == null && phase.getPhaseType() == PhaseType.REGULAR, showPhaseTabs, dir, result, page.matchday());
            for (var joined : page.joined()) {
                var redirect = new Context(Locale.ENGLISH);
                redirect.setVariable("target", SiteAddresses.after(fileBaseName, page.matchday().getId()));
                redirect.setVariable("title", "Standings after " + page.label());
                redirect.setVariable("notice", "All groups share this table.");
                templateWriter.write("site/redirect", redirect, dir.resolve(SiteAddresses.after(fileBaseName, joined.getId())),
                        ctx.outPath(), ctx.activeSeasonId(), ctx.activeSeasonName());
                result.incrementPages();
            }
        }
    }

    private void writeStandingsFile(GenerationContext ctx, List<SeasonPhase> allPhases,
                                    SeasonPhase phase, UUID groupId, String fileBaseName,
                                    boolean isLegacyView, boolean showPhaseTabs,
                                    Path dir, SiteGeneratorService.GenerationResult result) throws IOException {
        writeStandingsFile(ctx, allPhases, phase, groupId, fileBaseName, isLegacyView, showPhaseTabs, dir, result, null);
    }

    /**
     * Writes a single standings HTML file for the given phase (and optional group).
     *
     * @param phase the phase whose standings to render
     * @param groupId nullable; when non-null the page is the per-group view (no Group column,
     *     Buchholz column rendered when format=Swiss)
     * @param fileBaseName file name without ".html" suffix (e.g. "standings",
     *     "standings-regular", "standings-regular-group-<id>")
     * @param isLegacyView true for the legacy {@code standings.html} (combined REGULAR view);
     *     drives the legacy URL pattern in the phase-tab href computation
     * @param past nullable; the matchday after which the table stops, written to {@code <base>-after-<matchday>.html}
     */
    private void writeStandingsFile(GenerationContext ctx, List<SeasonPhase> allPhases,
                                    SeasonPhase phase, UUID groupId, String fileBaseName,
                                    boolean isLegacyView, boolean showPhaseTabs,
                                    Path dir, SiteGeneratorService.GenerationResult result, Matchday past) throws IOException {
        var season = ctx.season();
        boolean isGroupsLayout = phase.getLayout() == PhaseLayout.GROUPS;
        boolean isCombinedView = groupId == null;
        boolean useBuchholz = StandingsService.ranksByBuchholz(phase, groupId);
        List<StandingsService.TeamStanding> standings = past != null ? standingsService.standingsThrough(past, groupId)
                : standingsService.officialStandings(phase.getId(), groupId);
        // Past pages belong to the phase's own files, also when the current table is the legacy standings.html.
        String perPhaseFileBase = SiteAddresses.ofPhase(SiteAddresses.STANDINGS, phase.getPhaseType());
        String pastBase = groupId == null ? perPhaseFileBase : fileBaseName;
        String currentHref = SiteAddresses.page(isLegacyView ? SiteAddresses.STANDINGS : fileBaseName);
        var pages = standingsService.matchdayPages(phase.getId(), groupId);
        int selected = IntStream.range(0, pages.size())
                .filter(i -> past != null && pages.get(i).shows(past.getId()))
                .findFirst().orElse(Math.max(0, pages.size() - 1));
        var pager = MatchdayPager.of(pages, selected,
                page -> page.current() ? currentHref : SiteAddresses.after(pastBase, page.matchday().getId()));

        // empty-state: build 0-point roster from PhaseTeam rows when standings list is empty
        boolean emptyState = standings.isEmpty();
        if (emptyState) {
            var roster = groupId != null
                    ? phaseTeamRepository.findByPhaseIdAndGroupId(phase.getId(), groupId)
                    : phaseTeamRepository.findByPhaseId(phase.getId());
            standings = roster.stream()
                    .map(pt -> {
                        var ts = new StandingsService.TeamStanding(pt.getTeam());
                        ts.setGroup(pt.getGroup());
                        return ts;
                    })
                    .toList();
        }

        // Build teamSlugMap (relative href to team profile within the season directory)
        var teamSlugMap = new HashMap<UUID, String>();
        for (var s : standings) {
            teamSlugMap.put(s.getTeam().getId(),
                    SiteAddresses.team(s.getTeam().getId()));
        }

        // Tab row for season phases (visible when ≥2 phases).
        List<PhaseTabView> phaseTabs = showPhaseTabs
                ? buildPhaseTabs(allPhases, phase.getPhaseType(), isLegacyView)
                : List.of();

        // Group sub-tab row (visible when current phase is GROUPS-layout).
        // phaseFileBase is ALWAYS per-phase (group sub-tab files only exist as
        // standings-{phase}-group-{groupId}.html — there is no legacy group variant).
        // combinedHref is the legacy URL on the combined-REGULAR view, per-phase URL otherwise.
        boolean showGroupTabs = isGroupsLayout;
        String combinedHref = SiteAddresses.page(isLegacyView ? SiteAddresses.STANDINGS : perPhaseFileBase);
        List<GroupSubTabView> groupTabs = showGroupTabs
                ? buildGroupTabs(phase, combinedHref, groupId)
                : List.of();

        boolean showGroupColumn = isGroupsLayout && isCombinedView;
        boolean showBuchholz = useBuchholz;

        // Build Thymeleaf context
        var tplCtx = new Context(Locale.ENGLISH);
        tplCtx.setVariable("season", season);
        tplCtx.setVariable("standings", standings);
        tplCtx.setVariable("teamSlugMap", teamSlugMap);
        tplCtx.setVariable("teamLooks", ctx.looks().of(standings.stream().map(StandingsService.TeamStanding::getTeam).toList()));
        tplCtx.setVariable("currentPage", "standings"); // sub-nav stays coarse
        tplCtx.setVariable("seasonName", season.title());
        tplCtx.setVariable("hasPlayoff", ctx.hasPlayoff());
        tplCtx.setVariable("breadcrumbCurrent", "Standings");
        tplCtx.setVariable("matchdays", pager);
        tplCtx.setVariable("pageTitle", "Standings " + (past != null ? "after " + pager.getLabel() + " " : "") + season.title());
        tplCtx.setVariable("showPhaseTabs", showPhaseTabs);
        tplCtx.setVariable("phaseTabs", phaseTabs);
        tplCtx.setVariable("showGroupTabs", showGroupTabs);
        tplCtx.setVariable("groupTabs", groupTabs);
        tplCtx.setVariable("showGroupColumn", showGroupColumn);
        tplCtx.setVariable("showBuchholz", showBuchholz);
        tplCtx.setVariable("emptyState", emptyState);
        tplCtx.setVariable("emptyStateHeading", "No results recorded yet.");
        tplCtx.setVariable("emptyStateBody", "Standings will appear once race results are recorded.");

        templateWriter.write("site/standings", tplCtx, dir.resolve(past != null ? SiteAddresses.after(pastBase, past.getId()) : SiteAddresses.page(fileBaseName)),
                ctx.outPath(), ctx.activeSeasonId(), ctx.activeSeasonName());
        result.incrementPages();
    }

    /**
     * Builds the phase-tab row entries for any standings page.
     *
     * @param currentPhaseType the phase type whose page is currently being rendered (for active flag)
     * @param isLegacyView true when rendering the legacy {@code standings.html} (REGULAR combined);
     *     drives REGULAR-tab href to "standings.html" instead of "standings-regular.html"
     */
    private List<PhaseTabView> buildPhaseTabs(List<SeasonPhase> phases, PhaseType currentPhaseType,
                                              boolean isLegacyView) {
        var tabs = new ArrayList<PhaseTabView>();
        for (SeasonPhase p : phases) {
            String label = hasText(p.getLabel())
                    ? p.getLabel()
                    : capitalize(p.getPhaseType().name());
            String href;
            if (p.isBracket()) {
                href = SiteAddresses.PLAYOFF;
            } else if (isLegacyView && p.getPhaseType() == PhaseType.REGULAR) {
                href = SiteAddresses.page(SiteAddresses.STANDINGS); // legacy URL is the REGULAR canonical
            } else {
                href = SiteAddresses.page(SiteAddresses.ofPhase(SiteAddresses.STANDINGS, p.getPhaseType()));
            }
            boolean active = p.getPhaseType() == currentPhaseType;
            tabs.add(new PhaseTabView(label, href, active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    /**
     * Builds the group sub-tab row entries (Combined first, then one per group in sortIndex order).
     *
     * @param phase the GROUPS-layout phase whose sub-tabs are being rendered
     * @param combinedHref the "Combined" tab href: {@code standings.html} on the legacy view,
     *     {@code standings-{phase}.html} on the per-phase view
     * @param activeGroupId nullable; null on combined view, set on per-group view
     */
    private List<GroupSubTabView> buildGroupTabs(SeasonPhase phase, String combinedHref, UUID activeGroupId) {
        var tabs = new ArrayList<GroupSubTabView>();
        boolean combinedActive = activeGroupId == null;
        tabs.add(new GroupSubTabView("Combined", combinedHref, combinedActive, ARIA_CONTROLS_ID));
        for (SeasonPhaseGroup g : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
            String href = SiteAddresses.page(SiteAddresses.ofGroup(SiteAddresses.STANDINGS, phase.getPhaseType(), g.getId()));
            boolean active = activeGroupId != null && activeGroupId.equals(g.getId());
            tabs.add(new GroupSubTabView(g.getName(), href, active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    private String capitalize(String input) {
		if (input == null || input.isEmpty()) {
			return input;
		}
        return input.charAt(0) + input.substring(1).toLowerCase(Locale.ENGLISH);
    }
}
