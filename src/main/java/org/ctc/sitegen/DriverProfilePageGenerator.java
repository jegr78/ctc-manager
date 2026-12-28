package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.PickDisclosureService;
import org.ctc.sitegen.model.GenerationContext;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

@Slf4j
@Service
@RequiredArgsConstructor
public class DriverProfilePageGenerator {

    private static final List<PhaseType> PHASE_ORDER =
            List.of(PhaseType.REGULAR, PhaseType.PLAYOFF, PhaseType.PLACEMENT);

    private static final Map<PhaseType, String> PHASE_HEADINGS = Map.of(
            PhaseType.REGULAR, "Regular Season Results",
            PhaseType.PLAYOFF, "Playoff Results",
            PhaseType.PLACEMENT, "Placement Phase Results");

    private final TemplateWriter templateWriter;
    private final MatchdayTitles titles;
    private final SeasonDriverRepository seasonDriverRepository;
    private final RaceResultRepository raceResultRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final SeasonPhaseService seasonPhaseService;
    private final PickDisclosureService disclosure;

    /** Writes the profiles of the season and returns their drivers, each with the team it names or null. */
    public Map<Driver, Team> generate(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var seasonDrivers = seasonDriverRepository.findBySeasonId(season.getId());
        var generatedDriverIds = new HashSet<UUID>();
        var written = new LinkedHashMap<Driver, Team>();

        // showPhaseBreakdown is gated by season.phases.size() >= 2 (server-side flag).
        boolean seasonHasMultiplePhases =
                seasonPhaseService.findAllPhases(season.getId()).size() >= 2;

        // Season lineups (team eager-loaded via @EntityGraph) are fetched once and reused for both
        // the guest team resolution and the per-race fielding team lookup (no per-result query).
        // Lineups of races without a result stay private.
        var seasonResults = raceResultRepository.findByRaceMatchdaySeasonId(season.getId());
        var playedRaces = seasonResults.stream()
                .filter(org.ctc.domain.model.WalkoverScoring::countsForDriverStatistics)
                .map(r -> r.getRace().getId()).collect(Collectors.toSet());
        var allLineups = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId());
        var seasonLineups = allLineups.stream()
                .filter(rl -> playedRaces.contains(rl.getRace().getId())).toList();
        Map<String, RaceLineup> lineupLookup = new LinkedHashMap<>();
        for (var rl : seasonLineups) {
            lineupLookup.put(rl.getRace().getId() + ":" + rl.getDriver().getId(), rl);
        }

        for (var sd : seasonDrivers) {
            var driver = sd.getDriver();
			if (!generatedDriverIds.add(driver.getId())) {
				continue;
			}
            writeDriverProfile(ctx, season, driver, sd.getTeam(), seasonHasMultiplePhases, lineupLookup, result);
            written.put(driver, sd.getTeam());
        }

        // Second pass: pure guests appear only in a RaceLineup (no SeasonDriver row) and would
        // otherwise have no profile page. Deduped against the SeasonDriver pass via the same set.
        Map<UUID, Team> guestTeamByDriver = new LinkedHashMap<>();
        for (var rl : seasonLineups) {
            Team parent = rl.getTeam().getParentOrSelf();
            guestTeamByDriver.merge(rl.getDriver().getId(), parent,
                    (a, b) -> a.getId().compareTo(b.getId()) <= 0 ? a : b);
        }
        for (var driver : seasonLineups.stream().map(RaceLineup::getDriver).distinct().toList()) {
            if (!generatedDriverIds.add(driver.getId())) {
                continue;
            }
            Team team = guestTeamByDriver.get(driver.getId());
            if (team == null) {
                continue;
            }
            writeDriverProfile(ctx, season, driver, team, seasonHasMultiplePhases, lineupLookup, result);
            written.put(driver, team);
        }

        // Matchday pages and rankings link every driver with a result, also one without registration and lineup row.
        for (var raceResult : seasonResults) {
            var driver = raceResult.getDriver();
            if (org.ctc.domain.model.WalkoverScoring.isWalkover(raceResult.getRace()) || !generatedDriverIds.add(driver.getId())) {
                continue;
            }
            Team team = fieldedTeam(driver, seasonResults, allLineups);
            writeDriverProfile(ctx, season, driver, team, seasonHasMultiplePhases, lineupLookup, result);
            written.put(driver, team);
        }
        return written;
    }

    /** The team of a driver without registration in a race with his own result, or null when no lineup row names one. */
    private static Team fieldedTeam(Driver driver, List<RaceResult> seasonResults, List<RaceLineup> lineups) {
        var races = seasonResults.stream().filter(raceResult -> raceResult.getDriver().getId().equals(driver.getId()))
                .map(raceResult -> raceResult.getRace().getId()).collect(Collectors.toSet());
        return lineups.stream().filter(row -> row.getDriver().getId().equals(driver.getId()) && races.contains(row.getRace().getId()))
                .map(row -> row.getTeam().getParentOrSelf()).min(Comparator.comparing(Team::getId)).orElse(null);
    }

    private void writeDriverProfile(GenerationContext ctx, Season season, Driver driver, Team team,
                                    boolean seasonHasMultiplePhases,
                                    Map<String, RaceLineup> lineupLookup,
                                    SiteGeneratorService.GenerationResult result) throws IOException {
        var results = raceResultRepository.findByDriverId(driver.getId()).stream()
                .filter(org.ctc.domain.model.WalkoverScoring::countsForDriverStatistics)
                .filter(r -> r.getRace().getMatchday().getSeason().getId().equals(season.getId()))
                .toList();

        // A driver can have a lineup row in a played race without a result, and a result without a row.
        boolean showPhaseBreakdown = seasonHasMultiplePhases;
        LinkedHashMap<PhaseType, List<RaceResult>> resultsByPhase = new LinkedHashMap<>();
        if (showPhaseBreakdown) {
            Set<PhaseType> participatedPhases = lineupLookup.values().stream()
                    .filter(rl -> rl.getDriver().getId().equals(driver.getId()))
                    .map(rl -> rl.getRace().getMatchday().getPhase().getPhaseType())
                    .collect(Collectors.toCollection(HashSet::new));
            results.forEach(r -> participatedPhases.add(r.getRace().getMatchday().getPhase().getPhaseType()));
            for (PhaseType pt : PHASE_ORDER) {
				if (!participatedPhases.contains(pt)) {
					continue;
				}
                var phaseResults = results.stream()
                        .filter(r -> r.getRace().getMatchday().getPhase().getPhaseType() == pt)
                        .toList();
                // Include the phase even when its result list is empty — the driver participated.
                resultsByPhase.put(pt, phaseResults);
            }
            // Edge case: driver only participated in one phase even though season has >=2.

            if (resultsByPhase.size() < 2) {
                showPhaseBreakdown = false;
                resultsByPhase = new LinkedHashMap<>();
            }
        }

        var context = new Context(Locale.ENGLISH);
        context.setVariable("season", season);
        context.setVariable("driver", driver);
        context.setVariable("team", team);
        context.setVariable("profileRows", results.stream().map(r -> toProfileRow(r, team, lineupLookup)).toList());
        int total = results.stream().mapToInt(RaceResult::getPointsTotal).sum();
        context.setVariable("totalRaces", results.size());
        context.setVariable("totalPoints", total);
        context.setVariable("averagePoints", results.isEmpty() ? 0.0 : (double) total / results.size());
        context.setVariable("bestPosition", results.stream().filter(r -> r.shownOutcome() == org.ctc.domain.model.RaceOutcome.FINISHED)
                .map(RaceResult::getClassificationPosition).min(Integer::compareTo).orElse(null));

        context.setVariable("currentPage", "driver");
        context.setVariable("seasonName", season.title());
        context.setVariable("hasPlayoff", ctx.hasPlayoff());
        context.setVariable("breadcrumbCurrent", driver.getPsnId());
        context.setVariable("pageTitle", driver.getPsnId() + " · " + season.title());
        context.setVariable("showPhaseBreakdown", showPhaseBreakdown);
        LinkedHashMap<PhaseType, List<DriverProfileRow>> profileRowsByPhase = new LinkedHashMap<>();
        resultsByPhase.forEach((pt, list) ->
                profileRowsByPhase.put(pt, list.stream().map(r -> toProfileRow(r, team, lineupLookup)).toList()));
        context.setVariable("profileRowsByPhase", profileRowsByPhase);
        context.setVariable("phaseHeadings", PHASE_HEADINGS);

        var dir = ctx.directory().resolve("driver");
        Files.createDirectories(dir);
        templateWriter.write("site/driver-profile", context, dir.resolve(SiteAddresses.file(driver.getId())),
                ctx.outPath(), ctx.activeSeasonId(), ctx.activeSeasonName());
        result.incrementPages();
    }

    private DriverProfileRow toProfileRow(RaceResult result, Team profileTeam, Map<String, RaceLineup> lineupLookup) {
        RaceLineup lineup = lineupLookup.get(result.getRace().getId() + ":" + result.getDriver().getId());
        String matchdayUrl = "../" + SiteAddresses.matchday(result.getRace().getMatchday().getId());
        var trackName = disclosure.forPublic(result.getRace().getId()).trackName();
        boolean guest = lineup != null && lineup.isGuest();
        return new DriverProfileRow(result, guest, guest ? lineup.getTeam().getShortName() : null,
                opponent(result.getRace(), lineup != null ? lineup.getTeam() : profileTeam),
                titles.matchdayTitle(result.getRace().getMatchday()), matchdayUrl, trackName, Broadcast.of(result.getRace()));
    }

    /** The side the driver did not race for; both sides when his team is unknown or cannot be told from them. */
    private static String opponent(Race race, Team own) {
        Team home = race.getHomeTeam();
        Team away = race.getAwayTeam();
        if (away == null) return "Bye";
        if (home == null) return away.getShortName();
        if (own == null) return home.getShortName() + " vs " + away.getShortName();
        if (same(home, own)) return away.getShortName();
        if (same(away, own)) return home.getShortName();
        boolean homeOrganisation = same(home.getParentOrSelf(), own.getParentOrSelf());
        boolean awayOrganisation = same(away.getParentOrSelf(), own.getParentOrSelf());
        if (homeOrganisation == awayOrganisation) return home.getShortName() + " vs " + away.getShortName();
        return homeOrganisation ? away.getShortName() : home.getShortName();
    }

    private static boolean same(Team first, Team second) {
        return first.getId().equals(second.getId());
    }

    public record DriverProfileRow(RaceResult result, boolean guest, String fieldingTeamName, String opponent,
                                   String matchdayTitle, String matchdayUrl, String trackName, Broadcast broadcast) {
        /** Names the match behind a broadcast link for screen readers. */
        public String broadcastMatch() { return matchdayTitle + " against " + opponent; }
    }
}
