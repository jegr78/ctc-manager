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
import org.ctc.sitegen.model.MatchdaySpan;
import org.ctc.sitegen.model.RaceView;
import org.ctc.sitegen.model.SiteTime;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;
import static org.springframework.util.StringUtils.hasText;

@Slf4j
@Service
@RequiredArgsConstructor
public class MatchdaysPageGenerator {

    private static final String ARIA_CONTROLS_ID = "main-content";

    private final TemplateWriter templateWriter;
    private final MatchdayTitles titles;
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
        Path dir = ctx.directory();
        Files.createDirectories(dir);
        var spans = spans(season.getId());

        writeIndexVariant(ctx, dir, SiteAddresses.page(SiteAddresses.MATCHDAYS),
                matchdayRepository.findByPhaseIdOrderBySortIndexAsc(regularPhase.getId()),
                allPhases, regularPhase, null,
                true, showPhaseTabs, spans, result);

        for (SeasonPhase phase : allPhases) {
            if (phase.isBracket()) {
                continue;
            }
            writeIndexVariant(ctx, dir, phaseFile(phase),
                    matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId()),
                    allPhases, phase, null,
                    false, showPhaseTabs, spans, result);

            if (phase.getLayout() == PhaseLayout.GROUPS) {
                for (SeasonPhaseGroup group : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
                    writeIndexVariant(ctx, dir, groupFile(phase, group),
                            matchdayService.findByPhaseIdAndGroupId(phase.getId(), group.getId()),
                            allPhases, phase, group.getId(),
                            false, showPhaseTabs, spans, result);
                }
            }
        }
    }

    private void writeIndexVariant(GenerationContext ctx, Path dir, String filename,
                                    List<Matchday> matchdays,
                                    List<SeasonPhase> allPhases, SeasonPhase currentPhase, UUID currentGroupId,
                                    boolean isLegacyView, boolean showPhaseTabs, Map<UUID, MatchdaySpan> spans,
                                    SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        boolean isGroupsLayout = currentPhase.getLayout() == PhaseLayout.GROUPS;

        List<PhaseTabView> phaseTabs = showPhaseTabs
                ? buildPhaseTabs(allPhases, currentPhase.getPhaseType(), isLegacyView)
                : List.of();

        boolean showGroupTabs = isGroupsLayout;
        String combinedHref = isLegacyView ? SiteAddresses.page(SiteAddresses.MATCHDAYS) : phaseFile(currentPhase);
        List<GroupSubTabView> groupTabs = showGroupTabs
                ? buildGroupTabs(currentPhase, combinedHref, currentGroupId)
                : List.of();

        var matchdayLinkMap = new LinkedHashMap<UUID, String>();
        var matchdayTitles = new HashMap<UUID, String>();
        for (var md : matchdays) {
            matchdayTitles.put(md.getId(), titles.matchdayTitle(md));
            matchdayLinkMap.put(md.getId(), SiteAddresses.matchday(md.getId()));
        }

        var tplCtx = new Context(Locale.ENGLISH);
        tplCtx.setVariable("season", season);
        tplCtx.setVariable("matchdays", matchdays);
        tplCtx.setVariable("matchdayLinkMap", matchdayLinkMap);
        tplCtx.setVariable("matchdayTitles", matchdayTitles);
        tplCtx.setVariable("matchdaySpans", spans);
        tplCtx.setVariable("currentPage", "matchdays");
        tplCtx.setVariable("seasonName", season.title());
        tplCtx.setVariable("hasPlayoff", ctx.hasPlayoff());
        tplCtx.setVariable("breadcrumbCurrent", "Matchdays");
        tplCtx.setVariable("pageTitle", "Matchdays — " + season.title());
        tplCtx.setVariable("showPhaseTabs", showPhaseTabs);
        tplCtx.setVariable("phaseTabs", phaseTabs);
        tplCtx.setVariable("showGroupTabs", showGroupTabs);
        tplCtx.setVariable("groupTabs", groupTabs);

        templateWriter.write("site/matchdays", tplCtx, dir.resolve(filename),
                ctx.outPath(), ctx.activeSeasonId(), ctx.activeSeasonName());
        result.incrementPages();
    }

    /** The first and last start of the races each matchday page shows; matchdays without a dated race are missing. */
    private Map<UUID, MatchdaySpan> spans(UUID seasonId) {
        var byMatchday = new HashMap<UUID, List<Race>>();
        raceRepository.findByMatchdaySeasonId(seasonId)
                .forEach(race -> byMatchday.computeIfAbsent(race.getMatchday().getId(), id -> new ArrayList<>()).add(race));
        var spans = new HashMap<UUID, MatchdaySpan>();
        byMatchday.forEach((id, races) -> {
            var starts = shownRaces(races).stream().map(Race::getDateTime).filter(Objects::nonNull).sorted().toList();
            if (!starts.isEmpty()) spans.put(id, MatchdaySpan.of(starts.getFirst(), starts.getLast()));
        });
        return spans;
    }

    /** The races a matchday page shows by pairing; a walkover pairing shows only its first. */
    private static List<Race> shownRaces(List<Race> races) {
        var walkoverPairings = new HashSet<UUID>();
        return byPairing(races).stream()
                .filter(race -> !WalkoverScoring.isWalkover(race) || walkoverPairings.add(WalkoverScoring.pairingId(race))).toList();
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
                href = SiteAddresses.PLAYOFF;
            } else if (isLegacyView && p.getPhaseType() == PhaseType.REGULAR) {
                href = SiteAddresses.page(SiteAddresses.MATCHDAYS);
            } else {
                href = phaseFile(p);
            }
            boolean active = p.getPhaseType() == currentPhaseType;
            tabs.add(new PhaseTabView(label, href, active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    private List<GroupSubTabView> buildGroupTabs(SeasonPhase phase, String combinedHref, UUID activeGroupId) {
        var tabs = new ArrayList<GroupSubTabView>();
        boolean combinedActive = activeGroupId == null;
        tabs.add(new GroupSubTabView("Combined", combinedHref, combinedActive, ARIA_CONTROLS_ID));
        for (SeasonPhaseGroup g : seasonPhaseGroupRepository.findByPhaseIdOrderBySortIndex(phase.getId())) {
            boolean active = activeGroupId != null && activeGroupId.equals(g.getId());
            tabs.add(new GroupSubTabView(g.getName(), groupFile(phase, g), active, ARIA_CONTROLS_ID));
        }
        return tabs;
    }

    private static String phaseFile(SeasonPhase phase) {
        return SiteAddresses.page(SiteAddresses.ofPhase(SiteAddresses.MATCHDAYS, phase.getPhaseType()));
    }

    private static String groupFile(SeasonPhase phase, SeasonPhaseGroup group) {
        return SiteAddresses.page(SiteAddresses.ofGroup(SiteAddresses.MATCHDAYS, phase.getPhaseType(), group.getId()));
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

        for (var matchday : matchdays) {
            var context = new Context(Locale.ENGLISH);
            context.setVariable("season", season);
            context.setVariable("matchday", matchday);
            var title = titles.matchdayTitle(matchday);
            context.setVariable("matchdayTitle", title);
            var sourceRaces = shownRaces(raceRepository.findByMatchdayId(matchday.getId()));
            boolean bracket = matchday.getPhase().isBracket();
            context.setVariable("backHref", bracket ? bracketHref(sourceRaces) : matchdaysIndexHref(matchday));
            context.setVariable("backLabel", bracket ? "Playoff bracket" : "Matchday overview");
            var representedMatches = sourceRaces.stream().filter(org.ctc.domain.model.WalkoverScoring::isWalkover)
                    .filter(r -> r.getMatch() != null).map(r -> r.getMatch().getId()).collect(java.util.stream.Collectors.toSet());
            var raceGroups = matchday.getGroup() == null ? matchGroups.raceGroupNames(sourceRaces) : java.util.Map.<java.util.UUID, String>of();
            var raceViews = sourceRaces.stream()
                    .map(r -> toRaceView(r, season, allLineups, ctx).inGroup(raceGroups.get(r.getId())).numbered(org.ctc.domain.model.WalkoverScoring.isWalkover(r) ? null : RaceNumbering.label(r))).toList();
            var allViews = new java.util.ArrayList<>(raceViews);
            for (var match : matchday.getMatches()) {
                if (match.getWalkoverTeam() != null && !representedMatches.contains(match.getId())) {
                    int home = match.getOfficialHomeScore(), away = match.getOfficialAwayScore();
                    allViews.add(new RaceView(match.getHomeTeam().getShortName() + (match.isWalkoverFor(match.getHomeTeam()) ? " (w.o.)" : ""),
                            match.getAwayTeam().getShortName() + (match.isWalkoverFor(match.getAwayTeam()) ? " (w.o.)" : ""),
                            null, null, home, away, true, home > away, away > home, java.util.List.of(), null,
                            RacePenaltyTotals.calculate(home, away, 0, 0))
                            .detailed(new RaceView.Details(null, null, teamUrl(ctx, match.getHomeTeam()), teamUrl(ctx, match.getAwayTeam()),
                                    ctx.looks().of(match.getHomeTeam()), ctx.looks().of(match.getAwayTeam()), List.of(), Broadcast.of(match)))
                            .inGroup(matchday.getGroup() != null ? null : matchGroups.matchGroupNames(java.util.List.of(match)).get(match.getId())));
                }
            }
            context.setVariable("races", allViews);
            context.setVariable("dated", allViews.stream().anyMatch(view -> view.details().start() != null));

            context.setVariable("currentPage", bracket ? "playoff" : "matchdays");
            context.setVariable("seasonName", season.title());
            context.setVariable("hasPlayoff", ctx.hasPlayoff());
            context.setVariable("breadcrumbCurrent", title);
            context.setVariable("pageTitle", title);

            var dir = ctx.directory().resolve("matchday");
            Files.createDirectories(dir);
            templateWriter.write("site/matchday", context, dir.resolve(SiteAddresses.file(matchday.getId())),
                    ctx.outPath(), ctx.activeSeasonId(), ctx.activeSeasonName());
            result.incrementPages();
        }
    }

    private static String matchdaysIndexHref(Matchday matchday) {
        var phase = matchday.getPhase();
        return "../" + (phase.getLayout() == PhaseLayout.GROUPS && matchday.getGroup() != null
                ? groupFile(phase, matchday.getGroup()) : phaseFile(phase));
    }

    /** The bracket page, at the round of the matchday's races when they all belong to one. */
    private static String bracketHref(List<Race> races) {
        var rounds = races.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull)
                .map(matchup -> SiteAddresses.playoffRound(matchup.getRound())).distinct().toList();
        return "../" + (rounds.size() == 1 ? rounds.getFirst() : SiteAddresses.PLAYOFF);
    }

    private static String teamUrl(GenerationContext ctx, Team team) {
        String page = team == null ? null : ctx.teamPage(team.getId());
        return page == null ? null : "../" + page;
    }

    private RaceView.Details details(Race race, GenerationContext ctx) {
        return new RaceView.Details(SiteAddresses.raceAnchor(race.getId()), SiteTime.of(race.getDateTime()), teamUrl(ctx, race.getHomeTeam()),
                teamUrl(ctx, race.getAwayTeam()), ctx.looks().of(race.getHomeTeam()), ctx.looks().of(race.getAwayTeam()), otherRaces(race),
                Broadcast.of(race));
    }

    private List<RaceView.RaceLink> otherRaces(Race race) {
        if (race.getPlayoffMatchup() == null || WalkoverScoring.isWalkover(race)) return List.of();
        return TieBreakRule.ordered(race.getPlayoffMatchup().getRaces()).stream()
                .filter(other -> !other.getId().equals(race.getId()) && other.getMatchday() != null)
                .map(other -> new RaceView.RaceLink(RaceNumbering.label(other),
                        SiteAddresses.file(other.getMatchday().getId()) + "#" + SiteAddresses.raceAnchor(other.getId()))).toList();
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

    private RaceView toRaceView(Race race, Season season,
                                List<RaceLineup> seasonLineups, GenerationContext ctx) {
        var homeTeam = race.getHomeTeam();
        String homeShortName = homeTeam != null ? homeTeam.getShortName() : "TBD";

        var results = race.getResults().stream()
                .filter(result -> !org.ctc.domain.model.WalkoverScoring.isWalkover(race))
                .map(r -> {

                    var lineupOpt = seasonLineups.stream()
                            .filter(rl -> rl.getRace().getId().equals(race.getId())
                                    && rl.getDriver().getId().equals(r.getDriver().getId()))
                            .findFirst();
                    var team = lineupOpt.map(RaceLineup::getTeam).orElseGet(() -> r.getDriver().getSeasonDrivers().stream()
                            .filter(sd -> sd.getSeason().getId().equals(season.getId())).map(SeasonDriver::getTeam).findFirst().orElse(null));
                    String teamShortName = team == null ? "?" : team.getShortName();
                    String scoringTeamShortName = team == null ? "?" : team.getParentOrSelf().getShortName();
                    String driverProfileUrl = "../" + SiteAddresses.driver(r.getDriver().getId());
                    return new RaceView.ResultView(lineupOpt.map(RaceLineup::shownPsnId).orElse(r.getDriver().getPsnId()), teamShortName, scoringTeamShortName,
                            r.getClassificationPosition(), r.getQualiPosition(), r.isFastestLap(), r.getPointsTotal(),
                            driverProfileUrl, r.shownOutcome(), r.getPosition(), teamUrl(ctx, team));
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
        boolean quickScored = !hasResults && isQuickScored(race.getMatch());
        if (quickScored) {
            var match = race.getMatch();
            boolean swapped = homeTeam != null && match.getAwayTeam() != null && homeTeam.getId().equals(match.getAwayTeam().getId());
            homeTotal = swapped ? match.getAwayScore() : match.getHomeScore();
            awayTotal = swapped ? match.getHomeScore() : match.getAwayScore();
            homeTeamWon = swapped ? match.isAwayWinner() : match.isHomeWinner();
            awayTeamWon = swapped ? match.isHomeWinner() : match.isAwayWinner();
        }
        boolean tieBreak = quickScored ? race.getMatch().isWonOnTieBreak() : tieBreakWinner.isPresent();
        return new RaceView(homeShortName, awayShortName,
                publicPick.trackName(), publicPick.carName(), homeTotal, awayTotal, hasResults,
                homeTeamWon, awayTeamWon, results, publicPick.poolEntryLabel(), totals, tieBreak, quickScored, null, null, details(race, ctx));
    }

    /** A score stored for the whole match, without a driver result in any of its races. */
    private static boolean isQuickScored(Match match) {
        return match != null && match.getHomeScore() != null && match.getAwayScore() != null
                && match.getRaces().stream().allMatch(race -> race.getResults().isEmpty());
    }

}
