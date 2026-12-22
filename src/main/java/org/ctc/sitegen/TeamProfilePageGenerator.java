package org.ctc.sitegen;

import static org.springframework.util.StringUtils.hasText;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.sitegen.model.GenerationContext;
import org.ctc.sitegen.model.PhaseBreakdownEntry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;

/**
 * Helper bean for {@code site/team-profile.html} page generation.
 *
 * <p>Uses {@code RaceLineup} as the source of truth for driver-team assignments.
 * {@code copyLogoToAssets} is kept local to avoid circular dependencies with
 * {@code SiteGeneratorService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TeamProfilePageGenerator {

    private final TemplateWriter templateWriter;
    private final SiteSlugger siteSlugger;
    private final TeamRepository teamRepository;
    private final RaceLineupRepository raceLineupRepository;
    private final SeasonDriverRepository seasonDriverRepository;
    private final RaceResultRepository raceResultRepository;
    private final StandingsService standingsService;
    private final SeasonPhaseService seasonPhaseService;
    private final PhaseTeamRepository phaseTeamRepository;
    private final SharedProfilePageGenerator sharedProfilePageGenerator;
    private final org.ctc.domain.repository.SeasonTeamRepository seasonTeamRepository;

    @lombok.Setter
    @Value("${app.upload-dir:data/dev/uploads}")
    private String uploadDir;

    public void generate(GenerationContext ctx, SiteGeneratorService.GenerationResult result) throws IOException {
        var season = ctx.season();
        var outPath = ctx.outPath();
        var teams = teamRepository.findAll();
        // Phase-aware standings (REGULAR phase combined-view).
        var allPhases = seasonPhaseService.findAllPhases(season.getId());
        var regularPhase = seasonPhaseService.findRegularPhase(season.getId());
        var standings = standingsService.calculateStandings(regularPhase.getId(), null);

        // Pre-fetch results, lineup entries and season drivers for the season to avoid N+1 queries
        var seasonResults = raceResultRepository.findByRaceMatchdaySeasonId(season.getId()).stream()
                .filter(WalkoverScoring::countsForDriverStatistics).toList();
        var playedRaces = seasonResults.stream().map(r -> r.getRace().getId()).collect(Collectors.toSet());
        // Lineups of races without a result stay private.
        var playedLineups = raceLineupRepository.findByRaceMatchdaySeasonId(season.getId()).stream()
                .filter(rl -> playedRaces.contains(rl.getRace().getId())).toList();
        var fieldedTeams = new HashMap<String, Team>();
        playedLineups.forEach(rl -> fieldedTeams.put(raceDriver(rl.getRace(), rl.getDriver()), rl.getTeam()));
        var allSeasonDrivers = seasonDriverRepository.findBySeasonId(season.getId());

        // Pre-compute per-phase standings lists once per season (avoids N x M calculateStandings
        // calls when there are many teams). The map is keyed by phase id; each value is the
        // standings list for that phase's combined view (groupId=null).
        boolean seasonHasMultiplePhases = allPhases.size() >= 2;
        java.util.Map<java.util.UUID, List<StandingsService.TeamStanding>> phaseStandingsMap =
                new java.util.HashMap<>();
        if (seasonHasMultiplePhases) {
            for (SeasonPhase p : allPhases) {
                phaseStandingsMap.put(p.getId(),
                        standingsService.calculateStandings(p.getId(), null));
            }
        }

        var profileStandings = new ArrayList<>(standings);
        for (SeasonPhase p : allPhases) {
            if (p.getPhaseType() == PhaseType.PLAYOFF) continue;
            var phaseStandings = p.getId().equals(regularPhase.getId()) ? standings : phaseStandingsMap.get(p.getId());
            profileStandings.addAll(unplayedRoster(p, phaseStandings));
        }

        var generatedNames = new java.util.HashMap<java.util.UUID, String>();
        for (var team : teams) {
            var teamStanding = profileStandings.stream()
                    .filter(s -> s.getTeam().getId().equals(team.getId()))
                    .findFirst().orElse(null);

			if (teamStanding == null) {
				continue;
			}

            var context = new Context(Locale.ENGLISH);
            context.setVariable("season", season);
            context.setVariable("team", team);
            context.setVariable("standing", teamStanding);

            // Build the Phase Breakdown entries for this team. Visible only when (a) the season has
            // >=2 phases AND (b) the team participated in >=2 of them. Otherwise showPhaseBreakdown
            // is false and the section emits zero bytes (preserves byte-identity of generated HTML).
            boolean showPhaseBreakdown = seasonHasMultiplePhases;
            List<PhaseBreakdownEntry> phaseBreakdown = new ArrayList<>();
            if (showPhaseBreakdown) {
                for (SeasonPhase p : allPhases) {
                    String label = hasText(p.getLabel())
                            ? p.getLabel()
                            : capitalize(p.getPhaseType().name());
                    var phaseStandings = phaseStandingsMap.get(p.getId());
                    int idx = -1;
                    for (int i = 0; i < phaseStandings.size(); i++) {
                        var s = phaseStandings.get(i);
                        if (s.getTeam().getId().equals(team.getId())
                                || (s.getTeam().getParentTeam() != null
                                    && s.getTeam().getParentTeam().getId().equals(team.getId()))) {
                            idx = i;
                            break;
                        }
                    }
                    if (idx >= 0) {
                        var phaseStanding = phaseStandings.get(idx);
                        int rank = idx + 1;
                        String summary = String.format(Locale.ENGLISH, "%d%s place, %d pts",
                                rank, ordinalSuffix(rank), phaseStanding.getPoints());
                        phaseBreakdown.add(new PhaseBreakdownEntry(label, summary));
                    } else if (p.getPhaseType() == PhaseType.PLAYOFF) {
                        // PLAYOFF phase: standings are usually empty (no Match data; bracket-based).
                        // Fall back to PhaseTeam-roster check — PlayoffSeedingService.autoSeedBracket
                        // creates PhaseTeam rows for the seeded teams. If the team participated,
                        // emit a "Top {N}" summary based on the playoff bracket size.
                        // Open Question for Plan 7: derive bracket-result strings ("SF exit",
                        // "F exit", "Champion") from PlayoffMatchup outcomes.
                        var playoffRoster = phaseTeamRepository.findByPhaseId(p.getId());
                        boolean participated = playoffRoster.stream()
                                .anyMatch(pt -> pt.getTeam().getId().equals(team.getId())
                                        || (pt.getTeam().getParentTeam() != null
                                            && pt.getTeam().getParentTeam().getId().equals(team.getId())));
                        if (participated) {
                            String summary = "Top " + playoffRoster.size();
                            phaseBreakdown.add(new PhaseBreakdownEntry(label, summary));
                        }
                    }
                }
                // Edge case: team only participated in one phase even though season has >=2.
                // Fall back to showPhaseBreakdown=false to keep SC4 byte-identity for that team.
                if (phaseBreakdown.size() < 2) {
                    showPhaseBreakdown = false;
                    phaseBreakdown = new ArrayList<>();
                }
            }
            context.setVariable("showPhaseBreakdown", showPhaseBreakdown);
            context.setVariable("phaseBreakdown", phaseBreakdown);

            // A result counts for the team that fielded the driver, without a lineup row for his registered team.
            var registered = allSeasonDrivers.stream().filter(sd -> belongsTo(sd.getTeam(), team))
                    .map(SeasonDriver::getDriver).distinct().toList();
            var registeredIds = registered.stream().map(Driver::getId).collect(Collectors.toSet());
            var teamResults = seasonResults.stream().filter(r -> {
                var fielded = fieldedTeams.get(raceDriver(r.getRace(), r.getDriver()));
                return fielded != null ? belongsTo(fielded, team) : registeredIds.contains(r.getDriver().getId());
            }).toList();
            var fieldedDrivers = playedLineups.stream().filter(rl -> belongsTo(rl.getTeam(), team))
                    .map(RaceLineup::getDriver).distinct().toList();
            var driversToShow = fieldedDrivers.isEmpty() ? registered
                    : Stream.concat(fieldedDrivers.stream(), teamResults.stream().map(RaceResult::getDriver)).distinct().toList();

            var driverEntries = driversToShow.stream()
                    .map(driver -> {
                        int totalPoints = teamResults.stream().filter(r -> r.getDriver().getId().equals(driver.getId()))
                                .mapToInt(RaceResult::getPointsTotal).sum();
                        String driverProfileUrl = "../driver/" + ctx.slugs().driver(driver.getId()) + ".html";
                        return new SiteGeneratorService.DriverEntry(driver.getPsnId(), driverProfileUrl, totalPoints);
                    })
                    .toList();
            context.setVariable("drivers", driverEntries);

            // Compute assetsPath for this team profile page (same as writeTemplate does)
            Path teamDir = outPath.resolve("season").resolve(siteSlugger.slugify(season.getDisplayLabel())).resolve("team");
            String assetsPath = teamDir.relativize(outPath.resolve("assets")).toString().replace('\\', '/');

            String seasonLogo = seasonTeamRepository.findBySeasonIdAndTeamId(season.getId(), team.getId())
                    .map(org.ctc.domain.model.SeasonTeam::getEffectiveLogoUrl).orElse(team.getLogoUrl());
            String teamLogoRelPath = copyLogoToAssets(seasonLogo, outPath, assetsPath);
            context.setVariable("teamLogoRelPath", teamLogoRelPath);

            context.setVariable("currentPage", "team");
            context.setVariable("seasonSlug", siteSlugger.slugify(season.getDisplayLabel()));
            context.setVariable("seasonName", season.getName());
            context.setVariable("hasPlayoff", ctx.hasPlayoff());
            context.setVariable("playoffSeasonSlug", ctx.playoffSeasonSlug());
            context.setVariable("breadcrumbCurrent", team.getShortName());
            context.setVariable("pageTitle", team.getName());

            Files.createDirectories(teamDir);
            templateWriter.write("site/team-profile", context, teamDir.resolve(ctx.slugs().team(team.getId()) + ".html"),
                    ctx.outPath(), ctx.activeSeasonSlug(), ctx.activeSeasonName());
            result.incrementPages();
            generatedNames.put(team.getId(), team.getShortName());
        }
        sharedProfilePageGenerator.generate(ctx, SiteSlugKind.TEAM,
                outPath.resolve("season").resolve(siteSlugger.slugify(season.getDisplayLabel())).resolve("team"),
                generatedNames, result);
    }

    /** The teams the standings pages list at zero points because their phase or group has no result yet. */
    private List<StandingsService.TeamStanding> unplayedRoster(SeasonPhase phase, List<StandingsService.TeamStanding> played) {
        var playedGroups = played.stream().map(standing -> groupId(standing.getGroup())).toList();
        return phaseTeamRepository.findByPhaseId(phase.getId()).stream()
                .filter(row -> !playedGroups.contains(groupId(row.getGroup())))
                .map(row -> new StandingsService.TeamStanding(row.getTeam())).toList();
    }

    private static boolean belongsTo(Team candidate, Team team) {
        return candidate.getId().equals(team.getId()) || candidate.getParentOrSelf().getId().equals(team.getId());
    }

    private static String raceDriver(Race race, Driver driver) {
        return race.getId() + ":" + driver.getId();
    }

    private static java.util.UUID groupId(SeasonPhaseGroup group) {
        return group == null ? null : group.getId();
    }

    private static String ordinalSuffix(int n) {
		if (n >= 11 && n <= 13) {
			return "th";
		}
        return switch (n % 10) {
            case 1 -> "st";
            case 2 -> "nd";
            case 3 -> "rd";
            default -> "th";
        };
    }

    private static String capitalize(String input) {
		if (input == null || input.isEmpty()) {
			return input;
		}
        return input.charAt(0) + input.substring(1).toLowerCase(Locale.ENGLISH);
    }

    private String copyLogoToAssets(String logoUrl, Path outPath, String assetsPath) {
        return SiteLogos.copy(uploadDir, logoUrl, outPath, assetsPath);
    }
}
