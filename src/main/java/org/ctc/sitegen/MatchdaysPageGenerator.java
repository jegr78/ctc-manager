package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.service.MatchGroupService;
import org.ctc.domain.service.MatchdayService;
import org.ctc.domain.service.PickDisclosureService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.GroupSubTabView;
import org.ctc.sitegen.model.PhaseTabView;
import org.ctc.sitegen.model.RaceView;
import org.ctc.sitegen.model.SiteSlugs;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;
import static org.springframework.util.StringUtils.hasText;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchdaysPageGenerator {

    private static final String ARIA_CONTROLS_ID = "main-content";

    private final TemplateWriter templateWriter;
    private final SiteSlugger siteSlugger;
    private final MatchdayRepository matchdayRepository;
    private final RaceRepository raceRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final SeasonPhaseService seasonPhaseService;
    private final SeasonPhaseGroupRepository seasonPhaseGroupRepository;
    private final PickDisclosureService disclosure;
    private final org.ctc.domain.service.ScoringService scoring;
    private final MatchdayService matchdayService;
    private final MatchGroupService matchGroups;

    public void generateIndex(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var allPhases = seasonPhaseService.findAllPhases(season.getId());
        var regularPhase = allPhases.stream()
                .filter(p -> p.getPhaseType() == PhaseType.REGULAR)
                .findFirst()
                .orElseThrow();

        boolean showPhaseTabs = allPhases.size() >= 2;
        String seasonSlug = siteSlugger.slugify(season.getDisplayLabel());
        Path dir = ctx.outPath().resolve("season").resolve(seasonSlug);
        Files.createDirectories(dir);

        writeIndexVariant(ctx, dir, "matchdays.html",
                matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regularPhase.getId()),
                allPhases, regularPhase, null,
                true, showPhaseTabs, result);

        for (SeasonPhase phase : allPhases) {
            if (phase.isBracket()) {
                continue;
            }
            String phaseSlug = phaseSlug(phase);
            String phaseFileBase = "matchdays-" + phaseSlug;

            writeIndexVariant(ctx, dir, phaseFileBase + ".html",
                    matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()),
                    allPhases, phase, null,
                    false, showPhaseTabs, result);

            if (phase.getLayout() == PhaseLayout.GROUPS) {
                for (SeasonPhaseGroup group : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
                    String groupSlug = siteSlugger.slugify(group.getName());
                    String groupFileBase = phaseFileBase + "-group-" + groupSlug;
                    writeIndexVariant(ctx, dir, groupFileBase + ".html",
                            matchdayService.findByPhaseIdAndGroupId(phase.getId(), group.getId()),
                            allPhases, phase, group.getId(),
                            false, showPhaseTabs, result);
                }
            }
        }
    }

    private void writeIndexVariant(GenerationContext ctx, Path dir, String filename,
                                    List<Matchday> matchdays,
                                    List<SeasonPhase> allPhases, SeasonPhase currentPhase, UUID currentGroupId,
                                    boolean isLegacyView, boolean showPhaseTabs,
                                    SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        boolean isGroupsLayout = currentPhase.getLayout() == PhaseLayout.GROUPS;

        List<PhaseTabView> phaseTabs = showPhaseTabs
                ? buildPhaseTabs(allPhases, currentPhase.getPhaseType(), isLegacyView)
                : List.of();

        boolean showGroupTabs = isGroupsLayout;
        String perPhaseFileBase = "matchdays-" + phaseSlug(currentPhase);
        String combinedHref = isLegacyView ? "matchdays.html" : perPhaseFileBase + ".html";
        List<GroupSubTabView> groupTabs = showGroupTabs
                ? buildGroupTabs(currentPhase, perPhaseFileBase, combinedHref, currentGroupId)
                : List.of();

        var matchdayLinkMap = new LinkedHashMap<UUID, String>();
        var matchdayTitles = new HashMap<UUID, String>();
        for (var md : matchdays) {
            matchdayTitles.put(md.getId(), siteSlugger.matchdayTitle(md));
            matchdayLinkMap.put(md.getId(), "matchday/" + siteSlugger.matchdayFile(md));
        }

        var tplCtx = new Context(Locale.ENGLISH);
        tplCtx.setVariable("season", season);
        tplCtx.setVariable("matchdays", matchdays);
        tplCtx.setVariable("matchdayLinkMap", matchdayLinkMap);
        tplCtx.setVariable("matchdayTitles", matchdayTitles);
        tplCtx.setVariable("currentPage", "matchdays");
        tplCtx.setVariable("seasonSlug", siteSlugger.slugify(season.getDisplayLabel()));
        tplCtx.setVariable("seasonName", season.getName());
        tplCtx.setVariable("hasPlayoff", ctx.hasPlayoff());
        tplCtx.setVariable("playoffSeasonSlug", ctx.playoffSeasonSlug());
        tplCtx.setVariable("breadcrumbCurrent", "Matchdays");
        tplCtx.setVariable("pageTitle", "Matchdays — " + season.getDisplayLabel());
        tplCtx.setVariable("showPhaseTabs", showPhaseTabs);
        tplCtx.setVariable("phaseTabs", phaseTabs);
        tplCtx.setVariable("showGroupTabs", showGroupTabs);
        tplCtx.setVariable("groupTabs", groupTabs);

        templateWriter.write("site/matchdays", tplCtx, dir.resolve(filename),
                ctx.outPath(), ctx.activeSeasonSlug(), ctx.activeSeasonName());
        result.incrementPages();
    }

    private List<PhaseTabView> buildPhaseTabs(List<SeasonPhase> phases, PhaseType currentPhaseType,
                                              boolean isLegacyView) {
        var tabs = new ArrayList<PhaseTabView>();
        for (SeasonPhase p : phases) {
            String label = hasText(p.getLabel())
                    ? p.getLabel()
                    : capitalize(p.getPhaseType().name());
            String href;
            if (p.isBracket()) {
                href = "playoff.html";
            } else if (isLegacyView && p.getPhaseType() == PhaseType.REGULAR) {
                href = "matchdays.html";
            } else {
                href = "matchdays-" + phaseSlug(p) + ".html";
            }
            boolean active = p.getPhaseType() == currentPhaseType;
            tabs.add(new PhaseTabView(label, href, active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    private List<GroupSubTabView> buildGroupTabs(SeasonPhase phase, String phaseFileBase,
                                                 String combinedHref, UUID activeGroupId) {
        var tabs = new ArrayList<GroupSubTabView>();
        boolean combinedActive = activeGroupId == null;
        tabs.add(new GroupSubTabView("Combined", combinedHref, combinedActive, ARIA_CONTROLS_ID));
        for (SeasonPhaseGroup g : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
            String groupSlug = siteSlugger.slugify(g.getName());
            String href = phaseFileBase + "-group-" + groupSlug + ".html";
            boolean active = activeGroupId != null && activeGroupId.equals(g.getId());
            tabs.add(new GroupSubTabView(g.getName(), href, active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    private String phaseSlug(SeasonPhase phase) {
        return phase.getPhaseType().name().toLowerCase(Locale.ENGLISH);
    }

    private String capitalize(String input) {
		if (input == null || input.isEmpty()) {
			return input;
		}
        return input.charAt(0) + input.substring(1).toLowerCase(Locale.ENGLISH);
    }

    public void generateDetails(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var matchdays = matchdayRepository.findBySeasonIdOrderBySortIndexAsc(season.getId());

        var allLineups = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId());

        var files = new java.util.HashSet<String>();
        for (var matchday : matchdays) {
            if (!files.add(siteSlugger.matchdayFile(matchday))) {
                result.addError("Matchdays share the page " + siteSlugger.matchdayFile(matchday) + " in " + season.getDisplayLabel()
                        + ". Rename one of the matchdays labelled " + matchday.getLabel() + ".");
                continue;
            }
            var context = new Context(Locale.ENGLISH);
            context.setVariable("season", season);
            context.setVariable("matchday", matchday);
            var title = siteSlugger.matchdayTitle(matchday);
            context.setVariable("matchdayTitle", title);
            context.setVariable("matchdaysIndexHref", matchdaysIndexHref(matchday));
            var walkoverPairings = new java.util.HashSet<java.util.UUID>();
            var sourceRaces = byPairing(raceRepository.findByMatchdayId(matchday.getId()));
            var representedMatches = sourceRaces.stream().filter(org.ctc.domain.model.WalkoverScoring::isWalkover)
                    .filter(r -> r.getMatch() != null).map(r -> r.getMatch().getId()).collect(java.util.stream.Collectors.toSet());
            var raceGroups = matchday.getGroup() == null ? matchGroups.raceGroupNames(sourceRaces) : java.util.Map.<java.util.UUID, String>of();
            var raceViews = sourceRaces.stream()
                    .filter(r -> !org.ctc.domain.model.WalkoverScoring.isWalkover(r) || walkoverPairings.add(org.ctc.domain.model.WalkoverScoring.pairingId(r)))
                    .map(r -> toRaceView(r, season, "../driver/", allLineups, ctx.slugs()).inGroup(raceGroups.get(r.getId())).numbered(org.ctc.domain.model.WalkoverScoring.isWalkover(r) ? null : RaceNumbering.label(r))).toList();
            var allViews = new java.util.ArrayList<>(raceViews);
            for (var match : matchday.getMatches()) {
                if (match.getWalkoverTeam() != null && !representedMatches.contains(match.getId()) && walkoverPairings.add(match.getId())) {
                    int home = match.getOfficialHomeScore(), away = match.getOfficialAwayScore();
                    allViews.add(new RaceView(match.getHomeTeam().getShortName() + (match.isWalkoverFor(match.getHomeTeam()) ? " (w.o.)" : ""),
                            match.getAwayTeam().getShortName() + (match.isWalkoverFor(match.getAwayTeam()) ? " (w.o.)" : ""),
                            null, null, home, away, true, home > away, away > home, java.util.List.of(), null,
                            RacePenaltyTotals.calculate(home, away, 0, 0))
                            .inGroup(matchday.getGroup() != null ? null : matchGroups.matchGroupNames(java.util.List.of(match)).get(match.getId())));
                }
            }
            context.setVariable("races", allViews);

            context.setVariable("currentPage", "matchdays");
            context.setVariable("seasonSlug", siteSlugger.slugify(season.getDisplayLabel()));
            context.setVariable("seasonName", season.getName());
            context.setVariable("hasPlayoff", ctx.hasPlayoff());
            context.setVariable("playoffSeasonSlug", ctx.playoffSeasonSlug());
            context.setVariable("breadcrumbCurrent", title);
            context.setVariable("pageTitle", title);

            var dir = ctx.outPath().resolve("season").resolve(siteSlugger.slugify(season.getDisplayLabel())).resolve("matchday");
            Files.createDirectories(dir);
            templateWriter.write("site/matchday", context, dir.resolve(siteSlugger.matchdayFile(matchday)),
                    ctx.outPath(), ctx.activeSeasonSlug(), ctx.activeSeasonName());
            result.incrementPages();
        }
        generateRedirects(ctx, matchdays, files, result);
    }

    /** Pages at the addresses from the time when every group had its own matchday; a real page keeps its address. */
    private void generateRedirects(GenerationContext ctx, List<Matchday> matchdays, java.util.Set<String> files,
                                   SiteGeneratorService.GenerationResult result) throws IOException {
        var dir = ctx.outPath().resolve("season").resolve(siteSlugger.slugify(ctx.season().getDisplayLabel())).resolve("matchday");
        for (var matchday : matchdays) {
            var phase = matchday.getPhase();
            if (phase.getLayout() != PhaseLayout.GROUPS || phase.isBracket()) continue;
            for (var file : siteSlugger.formerMatchdayFiles(matchday, seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId()))) {
                if (!files.add(file)) continue;
                var context = new Context(Locale.ENGLISH);
                context.setVariable("target", siteSlugger.matchdayFile(matchday));
                context.setVariable("title", siteSlugger.matchdayTitle(matchday));
                templateWriter.write("site/matchday-redirect", context, dir.resolve(file), ctx.outPath(),
                        ctx.activeSeasonSlug(), ctx.activeSeasonName());
                result.incrementPages();
            }
        }
    }

    private String matchdaysIndexHref(Matchday matchday) {
        var phase = matchday.getPhase();
        if (phase.isBracket()) {
            return "../playoff.html";
        }
        String file = "../matchdays-" + phaseSlug(phase);
        if (phase.getLayout() == PhaseLayout.GROUPS && matchday.getGroup() != null) {
            file += "-group-" + siteSlugger.slugify(matchday.getGroup().getName());
        }
        return file + ".html";
    }

    /** The pairings by their first race, each with its races in running order. */
    private static List<Race> byPairing(List<Race> races) {
        var pairings = new java.util.LinkedHashMap<java.util.UUID, List<Race>>();
        races.stream().sorted(org.ctc.domain.model.TieBreakRule.LEG_ORDER).forEach(race -> {
            var pairing = race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getId()
                    : race.getMatch() != null ? race.getMatch().getId() : race.getId();
            pairings.computeIfAbsent(pairing, id -> new java.util.ArrayList<>()).add(race);
        });
        return pairings.values().stream().flatMap(List::stream).toList();
    }

    private RaceView toRaceView(Race race, Season season, String driverUrlPrefix,
                                List<RaceLineup> seasonLineups, SiteSlugs slugs) {
        var homeTeam = race.getHomeTeam();
        String homeShortName = homeTeam != null ? homeTeam.getShortName() : "TBD";

        var results = race.getResults().stream()
                .filter(org.ctc.domain.model.WalkoverScoring::countsForDriverStatistics)
                .map(r -> {

                    var lineupOpt = seasonLineups.stream()
                            .filter(rl -> rl.getRace().getId().equals(race.getId())
                                    && rl.getDriver().getId().equals(r.getDriver().getId()))
                            .findFirst();
                    String teamShortName = lineupOpt
                            .map(rl -> rl.getTeam().getShortName())
                            .orElseGet(() -> r.getDriver().getSeasonDrivers().stream()
                                    .filter(sd -> sd.getSeason().getId().equals(season.getId()))
                                    .map(sd -> sd.getTeam().getShortName())
                                    .findFirst().orElse("?"));
                    String scoringTeamShortName = lineupOpt
                            .map(rl -> rl.getTeam().getParentOrSelf().getShortName())
                            .orElseGet(() -> r.getDriver().getSeasonDrivers().stream()
                                    .filter(sd -> sd.getSeason().getId().equals(season.getId()))
                                    .map(sd -> sd.getTeam().getParentOrSelf().getShortName())
                                    .findFirst().orElse("?"));
                    String driverSlug = slugs.driver(r.getDriver().getId());
                    String driverProfileUrl = driverUrlPrefix + driverSlug + ".html";
                    return new RaceView.ResultView(lineupOpt.map(RaceLineup::shownPsnId).orElse(r.getDriver().getPsnId()), teamShortName, scoringTeamShortName,
                            r.getClassificationPosition(), r.getQualiPosition(), r.isFastestLap(), r.getPointsTotal(),
                            driverProfileUrl, r.isDisqualified(), r.getPosition());
                })
                .toList();

        String awayShortName = race.awayLabel();

        boolean walkover = org.ctc.domain.model.WalkoverScoring.isWalkover(race);
        if (walkover) {
            var forfeiter = org.ctc.domain.model.WalkoverScoring.forfeitingTeam(race);
            if (homeTeam != null && homeTeam.getId().equals(forfeiter.getId())) homeShortName += " (w.o.)";
            else awayShortName += " (w.o.)";
        }
        var totals = race.getResults().isEmpty() && !walkover ? RacePenaltyTotals.calculate(0, 0, 0, 0)
                : scoring.calculateRaceTotals(race, homeTeam == null ? null : homeTeam.getId());
        int homeTotal = totals.home().official();
        int awayTotal = totals.away().official();

        var publicPick = disclosure.forPublic(race.getId());

        boolean hasResults = walkover || !race.getResults().isEmpty();
        var tieBreakWinner = hasResults && homeTotal == awayTotal ? scoring.singleLegTieBreakWinner(race) : Optional.<Team>empty();
        boolean homeTieBreak = tieBreakWinner.filter(t -> homeTeam != null && t.getId().equals(homeTeam.getId())).isPresent();
        boolean homeTeamWon = hasResults && (homeTotal > awayTotal || homeTieBreak);
        boolean awayTeamWon = hasResults && (awayTotal > homeTotal || tieBreakWinner.isPresent() && !homeTieBreak);
        return new RaceView(homeShortName, awayShortName,
                publicPick.trackName(), publicPick.carName(), homeTotal, awayTotal, hasResults,
                homeTeamWon, awayTeamWon, results, publicPick.poolEntryLabel(), totals, tieBreakWinner.isPresent(), null, null);
    }

}
