package org.ctc.domain.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RaceResultRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.stats.StatsCandidates;
import org.ctc.domain.stats.StatsChoice;
import org.ctc.domain.stats.StatsLookupException;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.StatsScope;
import org.ctc.domain.stats.TeamStats;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Team figures for the public /stats command. Season figures are the team's row in the website's regular-season
 * standings; alltime figures are its row in the website's alltime standings with subteams rolled up to the parent.
 * Races, drivers and playoff results of a team replaced during a season count for its successor, like the standings row.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TeamStatsService {
    private final StatsSeasonService seasons;
    private final StandingsService standings;
    private final SeasonPhaseService phases;
    private final SeasonRepository seasonRows;
    private final TeamRepository teams;
    private final PhaseTeamRepository phaseTeams;
    private final PlayoffRepository playoffs;
    private final RaceRepository races;
    private final RaceLineupRepository lineups;
    private final RaceResultRepository results;
    private final SeasonDriverRepository registrations;
    private final StatsCandidates candidates = new StatsCandidates();

    public TeamStats stats(String nameOption, StatsScope scope, String seasonOption) {
        var counted = seasons.counted();
        return stats(nameOption, seasons.period(counted, scope, seasonOption), ids(counted));
    }

    /** Figures for an explicit period; teams resolve among the counted seasons and the period's own seasons. */
    public TeamStats stats(String nameOption, StatsPeriod period) {
        var known = new LinkedHashSet<>(ids(seasons.counted()));
        known.addAll(period.seasonIds());
        return stats(nameOption, period, known);
    }

    private TeamStats stats(String nameOption, StatsPeriod period, Collection<UUID> known) {
        var team = resolve(nameOption, known);
        var found = figures(period.alltime() ? team.getParentOrSelf() : team, period);
        if (found != null) return found;
        throw new StatsLookupException("No results for " + team.getName() + " in " + (period.alltime() ? "any season" : period.title()));
    }

    /** Figures of a known team without a name lookup or an exception; empty when it has no standings row in the period. */
    public java.util.Optional<TeamStats> find(UUID teamId, StatsPeriod period) {
        return teams.findById(teamId).map(team -> figures(team, period));
    }

    /** Alltime figures like {@link #find(UUID, StatsPeriod)} with the {@link #finalPlaces} of the same period. */
    public java.util.Optional<TeamStats> find(UUID teamId, StatsPeriod period, Map<UUID, Map<UUID, Integer>> finalPlaces) {
        return teams.findById(teamId).map(team -> alltime(team, period, finalPlaces));
    }

    /** A season's figures of every standings row of the team's organisation, its sub-teams as rows of their own. */
    public List<TeamStats> seasonEntries(UUID organisationId, StatsPeriod season) {
        return regularStandings(season.season().id()).stream().map(StandingsService.TeamStanding::getTeam)
                .filter(team -> team.getParentOrSelf().getId().equals(organisationId))
                .map(team -> season(team, season)).toList();
    }

    private TeamStats figures(Team team, StatsPeriod period) {
        return period.alltime() ? alltime(team, period, finalPlaces(period)) : season(team, period);
    }

    /** The team a name option means, a sub-team as itself although its alltime figures are those of the parent. */
    public TeamRef identify(String nameOption) {
        var team = resolve(nameOption, ids(seasons.counted()));
        return new TeamRef(team.getId(), team.getName());
    }

    public record TeamRef(UUID id, String name) { }

    public boolean exists(UUID teamId) { return teams.existsById(teamId); }

    /** Teams on a regular-season roster of the scoped seasons, plus their parents outside a season scope, matching the query. */
    public List<StatsChoice> choices(String query, StatsScope scope, String seasonOption) {
        UUID season = scope == StatsScope.SEASON ? seasons.seasonKey(seasonOption) : null;
        return candidates.choices(season == null ? "all" : season.toString(), () -> candidates(season), query);
    }

    void clearCaches() { candidates.clear(); }

    private List<StatsCandidates.Candidate> candidates(UUID season) {
        return rostered(season != null ? List.of(season) : ids(seasons.counted()), season == null).stream()
                .sorted(Comparator.comparing(Team::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(Team::getId))
                .map(StatsCandidates.Candidate::of)
                .toList();
    }

    /** The UUID an autocomplete choice carries, else one exact case-insensitive name or short name; a season answer reports a parent without its own row. */
    private Team resolve(String option, Collection<UUID> seasonIds) {
        if (option == null || option.isBlank()) throw new StatsLookupException("No team found");
        String wanted = option.strip();
        UUID id = StatsCandidates.uuid(wanted);
        var matches = rostered(seasonIds, true).stream().filter(team -> id != null ? team.getId().equals(id)
                : team.getName().equalsIgnoreCase(wanted) || team.getShortName().equalsIgnoreCase(wanted)).toList();
        if (matches.isEmpty()) throw new StatsLookupException("No team found");
        if (matches.size() > 1) throw new StatsLookupException("Several teams match, pick one from the list");
        return matches.getFirst();
    }

    /** Parents count alltime because alltime standings roll subteams up, even for a parent never rostered itself. */
    private List<Team> rostered(Collection<UUID> seasonIds, boolean withParents) {
        var found = new LinkedHashSet<Team>();
        for (UUID seasonId : seasonIds) {
            phases.findByType(seasonId, PhaseType.REGULAR).ifPresent(regular -> phaseTeams.findByPhaseId(regular.getId()).forEach(row -> {
                found.add(row.getTeam());
                if (withParents) found.add(row.getTeam().getParentOrSelf());
            }));
        }
        return List.copyOf(found);
    }

    private TeamStats season(Team team, StatsPeriod period) {
        UUID seasonId = period.season().id();
        var table = regularStandings(seasonId);
        int index = indexOf(table, standing -> standing.getTeam().getId().equals(team.getId()));
        if (index < 0) return null;
        var row = table.get(index);
        var season = seasonRows.findById(seasonId).orElseThrow();
        Predicate<Team> own = candidate -> candidate != null && season.activeTeam(candidate).getId().equals(team.getId());
        var playoffResult = playoffs.findAllBySeasonId(seasonId).stream().map(playoff -> playoffResult(playoff.getRounds(), own))
                .filter(Objects::nonNull).findFirst().orElse(null);
        return new TeamStats(team.getId(), team.getName(), period, index + 1, table.size(),
                row.getGroup() == null ? null : row.getGroup().getName(), row.getPlayed(), row.getWins(), row.getDraws(),
                row.getLosses(), row.getPointsFor(), row.getPointsAgainst(), row.getPoints(), races(Map.of(seasonId, own)),
                playoffResult, 0, null, 0, 0, topDrivers(Map.of(seasonId, own)), seasonId);
    }

    private TeamStats alltime(Team team, StatsPeriod period, Map<UUID, Map<UUID, Integer>> finalPlaces) {
        var counted = seasonRows.findAllById(period.seasonIds()).stream()
                .sorted(Season.CHRONOLOGICAL).toList();
        var table = standings.calculateAlltimeStandings(counted);
        int index = indexOf(table, standing -> standing.getTeam().getId().equals(team.getId()));
        if (index < 0) return null;
        var row = table.get(index);
        var ownBySeason = new HashMap<UUID, Predicate<Team>>();
        for (var season : counted) ownBySeason.put(season.getId(),
                candidate -> candidate != null && season.activeTeam(candidate).getParentOrSelf().getId().equals(team.getId()));
        int seasonCount = 0, bestRank = 0, bestCount = 0, appearances = 0, titles = 0;
        String bestSeason = null;
        UUID profileSeason = null;
        for (var season : counted) {
            var own = ownBySeason.get(season.getId());
            var regular = regularStandings(season.getId());
            int rank = indexOf(regular, standing -> own.test(standing.getTeam())) + 1;
            if (indexOf(regular, standing -> standing.getTeam().getId().equals(team.getId())) >= 0) profileSeason = season.getId();
            if (rank > 0) {
                seasonCount++;
                int best = finalResult(finalPlaces.get(season.getId()), regular, own);
                if (bestRank == 0 || best < bestRank) { bestRank = best; bestCount = 0; }
                if (best == bestRank) { bestCount++; bestSeason = StatsPeriod.StatsSeason.title(season); }
            }
            var playoff = playoffs.findBySeasonId(season.getId());
            if (playoff.isPresent()) {
                String result = playoffResult(playoff.get().getRounds(), own);
                if (result != null) appearances++;
                if ("Champion".equals(result)) titles++;
            }
        }
        String best = bestResult(bestRank, bestCount, bestSeason);
        return new TeamStats(team.getId(), team.getName(), period, index + 1, table.size(), null, row.getPlayed(), row.getWins(),
                row.getDraws(), row.getLosses(), row.getPointsFor(), row.getPointsAgainst(), row.getPoints(),
                races(ownBySeason), null, seasonCount, best, appearances, titles, topDrivers(ownBySeason), profileSeason);
    }

    /**
     * The places that count as a season's result, by season and team. They are the same for every team, so read them once
     * for several {@link #find(UUID, StatsPeriod, Map)} calls.
     */
    public Map<UUID, Map<UUID, Integer>> finalPlaces(StatsPeriod period) {
        var bySeason = new HashMap<UUID, Map<UUID, Integer>>();
        for (var season : seasonRows.findAllById(period.seasonIds())) {
            var brackets = playoffs.findAllBySeasonId(season.getId());
            var ranks = PlayoffPlaces.titleDecided(brackets) ? regularRanks(season.getId()) : Map.<UUID, Integer>of();
            bySeason.put(season.getId(), PlayoffPlaces.counted(season, brackets, ranks));
        }
        return bySeason;
    }

    /** The rank of each team in its group, without one in the whole table. */
    private Map<UUID, Integer> regularRanks(UUID seasonId) {
        var ranks = new HashMap<UUID, Integer>();
        phases.findByType(seasonId, PhaseType.REGULAR).ifPresent(regular -> {
            addRanks(ranks, regular.getId(), null);
            if (regular.getLayout() == PhaseLayout.GROUPS) regular.getGroups().forEach(group -> addRanks(ranks, regular.getId(), group.getId()));
        });
        return ranks;
    }

    private void addRanks(Map<UUID, Integer> ranks, UUID phaseId, UUID groupId) {
        var table = standings.officialStandings(phaseId, groupId);
        for (int index = 0; index < table.size(); index++) ranks.put(table.get(index).getTeam().getId(), index + 1);
    }

    /** The best of the team and its sub-teams in a season: each one's place in {@code places}, else its regular rank. */
    private static int finalResult(Map<UUID, Integer> places, List<StandingsService.TeamStanding> regular, Predicate<Team> own) {
        return java.util.stream.IntStream.range(0, regular.size()).filter(index -> own.test(regular.get(index).getTeam()))
                .map(index -> places.getOrDefault(regular.get(index).getTeam().getId(), index + 1)).min().orElseThrow();
    }

    /** "1st in X" for one season with the best result, "1st (2×, latest X)" when several seasons share it; null without a rank. */
    static String bestResult(int rank, int seasons, String latest) {
        if (rank == 0) return null;
        return seasons == 1 ? ordinal(rank) + " in " + latest : ordinal(rank) + " (" + seasons + "×, latest " + latest + ")";
    }

    private List<StandingsService.TeamStanding> regularStandings(UUID seasonId) {
        return phases.findByType(seasonId, PhaseType.REGULAR).map(regular -> standings.officialStandings(regular.getId(), null)).orElse(List.of());
    }

    /** The winner of the decided final, or the team that replaced it; empty while the title is open and without a playoff. */
    public Optional<Team> champion(UUID seasonId) {
        return playoffs.findBySeasonId(seasonId).flatMap(playoff -> PlayoffPlaces.champion(playoff.getRounds()).map(playoff.getSeason()::activeTeam));
    }

    /** What a team, its sub-teams or the teams it replaced reached in the bracket of a phase; empty without a matchup. */
    public Optional<String> bracketResult(UUID phaseId, UUID teamId) {
        return playoffs.findByPhaseId(phaseId).map(playoff -> playoffResult(playoff.getRounds(), candidate -> {
            if (candidate == null) return false;
            var active = playoff.getSeason().activeTeam(candidate);
            return active.getId().equals(teamId) || active.getParentOrSelf().getId().equals(teamId);
        }));
    }

    /**
     * "Champion" for the organisation of the winner of the final, whatever its other teams played for, the place of a decided or not played placement match, otherwise the label of the last
     * round the team reached on the way to the best place; null without a matchup.
     */
    static String playoffResult(List<PlayoffRound> rounds, Predicate<Team> own) {
        if (PlayoffPlaces.champion(rounds).filter(own).isPresent()) return "Champion";
        int bestPlace = rounds.stream().min(Comparator.comparingInt(PlayoffRound::getRoundIndex)).map(PlayoffRound::getBestPlace).orElse(1);
        PlayoffMatchup last = null, lastOnMainPath = null;
        for (var round : rounds.stream().sorted(Comparator.comparingInt(PlayoffRound::getRoundIndex)).toList()) {
            for (var matchup : round.getMatchups()) {
                if (!own.test(matchup.getTeam1()) && !own.test(matchup.getTeam2())) continue;
                last = matchup;
                if (round.getBestPlace() == bestPlace) lastOnMainPath = matchup;
            }
        }
        if (last == null) return null;
        var settled = PlayoffPlaces.withoutMatch(rounds).stream().filter(place -> own.test(place.team())).findFirst();
        if (settled.isPresent()) return ordinal(settled.get().place()) + " place";
        var round = last.getRound();
        int best = PlayoffField.of(rounds).bestPlace(round);
        if (round.getBestPlace() > 1 && round.getMatchups().size() == 1 && last.getWinner() != null) {
            return ordinal(own.test(last.getWinner()) ? best : best + 1) + " place";
        }
        if (last.isNotPlayed()) return ordinal(best) + " place";
        if (lastOnMainPath == null) return round.getLabel();
        return lastOnMainPath.getRound().getLabel();
    }

    private int races(Map<UUID, Predicate<Team>> ownBySeason) {
        int count = 0;
        for (var season : ownBySeason.entrySet()) {
            var own = season.getValue();
            for (Race race : races.findByMatchdaySeasonId(season.getKey())) {
                if (!race.getResults().isEmpty() && !WalkoverScoring.isWalkover(race) && (own.test(race.getHomeTeam()) || own.test(race.getAwayTeam()))) count++;
            }
        }
        return count;
    }

    /** The three drivers with the most counted points for the team that fielded them, or without a lineup row registered them. */
    private List<TeamStats.TopDriver> topDrivers(Map<UUID, Predicate<Team>> ownBySeason) {
        var points = new HashMap<UUID, TeamStats.TopDriver>();
        for (var season : ownBySeason.entrySet()) {
            Map<UUID, Map<UUID, Team>> fielded = new HashMap<>();
            for (var row : lineups.findByRaceMatchdaySeasonId(season.getKey())) {
                fielded.computeIfAbsent(row.getRace().getId(), id -> new HashMap<>()).put(row.getDriver().getId(), row.getTeam());
            }
            Map<UUID, Team> registered = new HashMap<>();
            for (var row : registrations.findBySeasonId(season.getKey())) registered.put(row.getDriver().getId(), row.getTeam());
            for (var result : results.findByRaceMatchdaySeasonId(season.getKey())) {
                if (!WalkoverScoring.countsForDriverStatistics(result)) continue;
                UUID driverId = result.getDriver().getId();
                var team = fielded.getOrDefault(result.getRace().getId(), Map.of()).getOrDefault(driverId, registered.get(driverId));
                if (season.getValue().test(team)) points.merge(driverId,
                        new TeamStats.TopDriver(driverId, result.getDriver().getPsnId(), result.getPointsTotal()),
                        (sum, next) -> new TeamStats.TopDriver(driverId, sum.psnId(), sum.points() + next.points()));
            }
        }
        return points.values().stream()
                .sorted(Comparator.comparingInt(TeamStats.TopDriver::points).reversed()
                        .thenComparing(TeamStats.TopDriver::psnId, String.CASE_INSENSITIVE_ORDER))
                .limit(3).toList();
    }

    private static <T> int indexOf(List<T> rows, Predicate<T> match) {
        for (int index = 0; index < rows.size(); index++) if (match.test(rows.get(index))) return index;
        return -1;
    }

    static String ordinal(int rank) {
        String suffix = rank % 100 >= 11 && rank % 100 <= 13 ? "th" : switch (rank % 10) { case 1 -> "st"; case 2 -> "nd"; case 3 -> "rd"; default -> "th"; };
        return rank + suffix;
    }

    private static List<UUID> ids(List<Season> list) { return list.stream().map(Season::getId).toList(); }
}
