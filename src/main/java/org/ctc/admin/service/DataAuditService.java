package org.ctc.admin.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.DataAuditFinding.Category;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.admin.dto.DataAuditReport;
import org.ctc.domain.model.Broadcast;
import org.ctc.domain.model.CarPoolMode;
import org.ctc.domain.model.CarPoolState;
import org.ctc.domain.model.MainTeamRule;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseTeam;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.PlayoffSeed;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.model.TieBreakRules;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PhaseTeamRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.PsnAliasRepository;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.PlayoffSeedingService;
import org.ctc.domain.service.ScoringService;
import org.ctc.domain.service.SeasonCarPoolService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static org.ctc.admin.dto.DataAuditFinding.Category.CAR_METADATA;
import static org.ctc.admin.dto.DataAuditFinding.Category.CAR_POOL;
import static org.ctc.admin.dto.DataAuditFinding.Category.PAIRING;
import static org.ctc.admin.dto.DataAuditFinding.Category.PHASE_GROUP;
import static org.ctc.admin.dto.DataAuditFinding.Category.PLAYOFF;
import static org.ctc.admin.dto.DataAuditFinding.Category.RACE_SETTINGS;
import static org.ctc.admin.dto.DataAuditFinding.Category.STALE_AGGREGATE;
import static org.ctc.admin.dto.DataAuditFinding.Category.SUCCESSION;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.RECONSTRUCTIBLE;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.UNDETERMINABLE;

@Slf4j
@Service
@RequiredArgsConstructor
public class DataAuditService {

	private final MatchRepository matchRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final PlayoffSeedRepository playoffSeedRepository;
	private final RaceRepository raceRepository;
	private final RaceLineupRepository raceLineupRepository;
	private final MatchdayRepository matchdayRepository;
	private final PhaseTeamRepository phaseTeamRepository;
	private final SeasonTeamRepository seasonTeamRepository;
	private final TeamRepository teamRepository;
	private final DriverRepository driverRepository;
    private final CarRepository carRepository;
    private final org.ctc.domain.repository.TrackRepository trackRepository;
	private final ScoringService scoringService;
    private final SeasonRepository seasonRepository;
    private final SeasonCarPoolService carPoolService;
    private final PickIntegrityAuditService pickIntegrity;
    private final IncidentIntegrityAuditService incidentIntegrity;
    private final RecordedIncidentAuditService recordedIncidents;
    private final LineupIntegrityAuditService lineupIntegrity;
    private final CatalogImageAuditService catalogImages;
    private final MusicAuditService musicLibrary;
    private final PlayoffHomeAuditService playoffHomes;
    private final SignupAuditService teamSignups;
    private final CommunityLinkAuditService communityLinks;
    private final RosterRequestAuditService rosterRequests;
	private final PsnAliasRepository psnAliasRepository;

	@Transactional(readOnly = true)
	public DataAuditReport audit() {
		Map<Category, List<DataAuditFinding>> findings = new EnumMap<>(Category.class);
		for (Category category : Category.values()) {
			findings.put(category, new ArrayList<>());
		}
		List<Match> matches = matchRepository.findAllForBackup();
		List<PhaseTeam> phaseTeams = phaseTeamRepository.findAllForBackup();
		List<PlayoffMatchup> matchups = playoffMatchupRepository.findAllForBackup();
		List<Race> races = raceRepository.findAllForBackup();
		Legs legs = new Legs(races, raceLineupRepository.findAllForBackup());

		auditResultPoints(races, findings.get(Category.RESULT_POINTS));
        auditTeamPenalties(races, findings.get(Category.TEAM_PENALTIES));
        auditDisqualifications(races, findings.get(Category.DRIVER_DISQUALIFICATIONS));
		auditMatchAggregates(matches, legs, findings.get(STALE_AGGREGATE));
		auditPlayoffAggregates(matchups, legs, findings.get(STALE_AGGREGATE));
		auditPairings(matches, findings.get(PAIRING));
		auditTieBreaks(matches, findings.get(PAIRING));
        auditSwissRounds(matchdayRepository.findAll(), matches, phaseTeams, findings.get(PAIRING));
        for (var race : races) {
            if (race.getPlayoffMatchup() != null && race.getMatch() != null && race.getMatch().getWalkoverTeam() != null)
                findings.get(PAIRING).add(new DataAuditFinding(PAIRING, AMBIGUOUS, "Race " + race.getId(),
                        "A playoff race has a walkover on its regular pairing anchor.",
                        "Review the playoff decision and regular anchor. Preserve historical evidence; do not award both walkovers."));
        }
		auditLegs(races, findings);
		findings.get(PAIRING).addAll(playoffHomes.inspect(matchups));
		auditPhaseGroups(matches, phaseTeams, findings.get(PHASE_GROUP));
		var phasesWithBracket = matchups.stream().map(matchup -> matchup.getRound().getPlayoff().getPhase().getId())
				.collect(Collectors.toSet());
		seasonRepository.findAll().stream().flatMap(season -> season.getPhases().stream())
				.filter(phase -> phase.getLayout() == PhaseLayout.BRACKET && (phase.getPhaseType() == PhaseType.REGULAR
						|| phase.getPhaseType() == PhaseType.PLACEMENT && !phasesWithBracket.contains(phase.getId())))
				.forEach(phase -> findings.get(PHASE_GROUP).add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS,
						"Phase %s · %s".formatted(phaseName(phase), phase.getId()), "The phase has the BRACKET layout but no bracket",
						"Delete the phase and create it again with its bracket, or as a table")));
		auditHomeTracks(races, findings.get(RACE_SETTINGS));
        findings.get(Category.SEASON_CONFIGURATION).addAll(auditActiveSeasons(seasonRepository.findAll()));
		auditSuccession(seasonTeamRepository.findAllForBackup(), phaseTeams, findings.get(SUCCESSION));
		auditPlayoffs(matchups, legs, findings.get(PLAYOFF));
		auditPlayoffTieBreaks(matchups, findings.get(PLAYOFF));
		matches.stream().filter(match -> !Broadcast.isValidLink(match.getStreamLink()) && match.playoffMatchup() == null)
				.forEach(match -> findings.get(Category.BROADCASTS).add(invalidStreamLink(describe(match), "match edit page")));
		matches.stream().filter(match -> Broadcast.clean(match.getStreamLink()) != null && match.playoffMatchup() != null
						&& Broadcast.clean(match.playoffMatchup().getStreamLink()) == null)
				.forEach(match -> findings.get(Category.BROADCASTS).add(new DataAuditFinding(Category.BROADCASTS, AMBIGUOUS, describe(match),
						"The match has a stored stream link, but its playoff matchup has none, so neither the website nor Discord posts show it",
						"Enter the link on the matchup page. Ignore this entry if the link belongs to another pair")));
		matchups.stream().filter(matchup -> !Broadcast.isValidLink(matchup.getStreamLink()))
				.forEach(matchup -> findings.get(Category.BROADCASTS).add(invalidStreamLink(describe(matchup), "matchup page")));
		auditSeedNumbers(playoffSeedRepository.findAllForBackup(), findings.get(PLAYOFF));
        auditCarMetadata(findings.get(CAR_METADATA));
        auditCarPools(races, findings.get(CAR_POOL));
        for (var track : trackRepository.findAll()) {
            try {
                org.ctc.domain.model.TrackEnvironmentValues.from(track);
                org.ctc.domain.model.TrackEnvironmentProvenance.requireConsistent(track);
                if (track.getEnvironmentVersion() < 0) throw new org.ctc.domain.exception.BusinessRuleException("Invalid environment version");
            } catch (RuntimeException invalid) {
                findings.get(Category.TRACK_ENVIRONMENT).add(new DataAuditFinding(Category.TRACK_ENVIRONMENT, UNDETERMINABLE,
                        "Track " + track.getId(), "Stored environment metadata is invalid.", "Review this concrete layout; do not infer values from another layout."));
            }
        }
        pickIntegrity.inspect().forEach(finding -> findings.get(finding.category()).add(finding));
        findings.get(Category.INCIDENT_REPORTS).addAll(incidentIntegrity.inspect());
        findings.get(Category.INCIDENT_REPORTS).addAll(recordedIncidents.inspect());
        findings.get(Category.LINEUPS).addAll(lineupIntegrity.inspect());
        findings.get(Category.CATALOG_IMAGES).addAll(catalogImages.inspect());
        findings.get(Category.MUSIC_LIBRARY).addAll(musicLibrary.inspect());
        findings.get(Category.TEAM_SIGNUPS).addAll(teamSignups.inspect());
        findings.get(Category.ROSTER_REQUESTS).addAll(rosterRequests.inspect());
		auditTeamParents(matches, matchups, phaseTeams, findings.get(Category.TEAM_PARENTS));
        findings.get(Category.COMMUNITY_LINKS).addAll(communityLinks.inspect());
		auditDriverNames(findings.get(Category.DRIVER_NAMES));
		auditLineupPsnIds(findings.get(Category.DRIVER_NAMES));

		List<DataAuditReport.Section> sections = findings.entrySet().stream()
				.map(entry -> new DataAuditReport.Section(entry.getKey(), List.copyOf(entry.getValue())))
				.toList();
		DataAuditReport report = new DataAuditReport(Instant.now().truncatedTo(ChronoUnit.SECONDS), sections);
		log.info("Data audit found {} findings", report.total());
		return report;
	}

	private void auditTeamParents(List<Match> matches, List<PlayoffMatchup> matchups, List<PhaseTeam> phaseTeams, List<DataAuditFinding> out) {
		var teams = teamRepository.findAllForBackup();
		teams.stream().filter(team -> team.isSubTeam() && !team.getParentTeam().canBeParent())
				.forEach(team -> out.add(new DataAuditFinding(Category.TEAM_PARENTS, AMBIGUOUS, "Team %s · %s".formatted(team.getShortName(), team.getId()),
						"The parent team %s is itself a sub-team, so results of %s do not reach the top team"
								.formatted(team.getParentTeam().getShortName(), team.getShortName()),
						"Choose another parent team, or none, on the team page")));
		teams.stream().filter(Team::lacksLookOfParent)
				.forEach(team -> out.add(new DataAuditFinding(Category.TEAM_PARENTS, RECONSTRUCTIBLE, "Team %s · %s".formatted(team.getShortName(), team.getId()),
						"%s lacks a logo or a color that its parent team %s has".formatted(team.getShortName(), team.getParentTeam().getShortName()),
						"Save the parent team on its team page; it passes on what its sub-teams lack")));
		var entries = seasonTeamRepository.findAllForBackup();
		Set<List<UUID>> places = entries.stream().map(entry -> List.of(entry.getSeason().getId(), entry.getTeam().getId())).collect(Collectors.toSet());
		entries.stream().filter(entry -> !entry.isReplaced() && entry.getTeam().isSubTeam()
						&& !places.contains(List.of(entry.getSeason().getId(), entry.getTeam().getParentTeam().getId())))
				.forEach(entry -> out.add(new DataAuditFinding(Category.TEAM_PARENTS, RECONSTRUCTIBLE,
						"Season " + entry.getSeason().getDisplayLabel() + " · " + entry.getSeason().getId(),
						"%s takes part without its parent team %s".formatted(entry.getTeam().getShortName(), entry.getTeam().getParentTeam().getShortName()),
						"Add the parent team to the season; it is only registered there, without a place in a phase")));
		auditMainTeamPlaces(phaseTeams, out);
		auditNamedMainTeams(matches, matchups, phaseTeams, out);
		matches.stream().filter(match -> MainTeamRule.isOpen(match)
						&& MainTeamRule.pairingRejection(match.getMatchday().getSeason(), match.getHomeTeam(), match.getAwayTeam()) != null)
				.forEach(match -> out.add(openFamilyPairing(describe(match))));
		matchups.stream().filter(matchup -> MainTeamRule.isOpen(matchup)
						&& MainTeamRule.pairingRejection(matchup.getRound().getPlayoff().getSeason(), matchup.getTeam1(), matchup.getTeam2()) != null)
				.forEach(matchup -> out.add(openFamilyPairing(describe(matchup))));
	}

	private static void auditMainTeamPlaces(List<PhaseTeam> phaseTeams, List<DataAuditFinding> out) {
		phaseTeams.stream().collect(Collectors.groupingBy(place -> place.getPhase().getSeason(), LinkedHashMap::new,
				Collectors.mapping(PhaseTeam::getTeam, Collectors.toSet()))).forEach((season, holders) -> {
			var entered = holders.stream().filter(team -> !MainTeamRule.isReplaced(season, team)).toList();
			entered.stream().filter(sub -> sub.isSubTeam() && entered.stream().anyMatch(main -> main.getId().equals(sub.getParentTeam().getId())))
					.collect(Collectors.groupingBy(Team::getParentTeam)).forEach((main, subs) -> out.add(new DataAuditFinding(Category.TEAM_PARENTS, AMBIGUOUS,
							"Season " + season.getDisplayLabel() + " · " + season.getId(),
							"%s holds a place in a phase beside its sub-teams %s".formatted(main.getShortName(),
									subs.stream().map(Team::getShortName).sorted().collect(Collectors.joining(", "))),
							"Remove the place of the main team or of its sub-teams in the roster of the phase; the main team stays registered in the season")));
		});
	}

	private static void auditNamedMainTeams(List<Match> matches, List<PlayoffMatchup> matchups, List<PhaseTeam> phaseTeams, List<DataAuditFinding> out) {
		var named = new LinkedHashMap<Season, Map<Team, Integer>>();
		matches.stream().filter(match -> match.playoffMatchup() == null)
				.forEach(match -> countNamed(named, match.getMatchday().getSeason(), match.getHomeTeam(), match.getAwayTeam()));
		matchups.forEach(matchup -> countNamed(named, matchup.getRound().getPlayoff().getSeason(), matchup.getTeam1(), matchup.getTeam2()));
		named.forEach((season, counts) -> {
			var holders = phaseTeams.stream().filter(place -> place.getPhase().getSeason().getId().equals(season.getId())).map(PhaseTeam::getTeam).toList();
			counts.forEach((team, count) -> {
				if (!MainTeamRule.isOnlyRegistered(season, team, holders)) return;
				out.add(new DataAuditFinding(Category.TEAM_PARENTS, AMBIGUOUS, "Season " + season.getDisplayLabel() + " · " + season.getId(),
						"%s is named in %d pairing%s without a place in a phase, beside its sub-teams %s".formatted(team.getShortName(), count, count == 1 ? "" : "s",
								MainTeamRule.subTeams(season, team).stream().map(Team::getShortName).collect(Collectors.joining(", "))),
						"Check which team took part. Name the sub-team in the pairing, or remove the sub-teams from the season"));
			});
		});
	}

	private static void countNamed(Map<Season, Map<Team, Integer>> named, Season season, Team first, Team second) {
		var counts = named.computeIfAbsent(season, key -> new LinkedHashMap<>());
		Stream.of(Optional.ofNullable(first), Optional.ofNullable(second)).flatMap(Optional::stream).forEach(team -> counts.merge(team, 1, Integer::sum));
	}

	private static DataAuditFinding openFamilyPairing(String subject) {
		return new DataAuditFinding(Category.TEAM_PARENTS, AMBIGUOUS, subject,
				"A parent and its sub-team still have to play against each other, and the home team would get every point",
				"Change or delete the pairing");
	}

	/** The database keeps PSN IDs and aliases unique only within their own table. */
	private void auditDriverNames(List<DataAuditFinding> out) {
		var byPsnId = driverRepository.findAll().stream()
				.collect(Collectors.toMap(driver -> driver.getPsnId().toLowerCase(Locale.ROOT), driver -> driver, (first, second) -> first));
		for (var alias : psnAliasRepository.findAllForBackup()) {
			var other = byPsnId.get(alias.getAlias().toLowerCase(Locale.ROOT));
			if (other != null && !other.getId().equals(alias.getDriver().getId())) {
				out.add(new DataAuditFinding(Category.DRIVER_NAMES, AMBIGUOUS, "Driver " + alias.getDriver().getPsnId(),
						"The alias '%s' is the PSN ID of another driver".formatted(alias.getAlias()),
						"Merge the two profiles, or remove the alias"));
			}
		}
	}

	private void auditLineupPsnIds(List<DataAuditFinding> out) {
		for (var row : raceLineupRepository.findWithPsnId()) {
			var driver = row.getDriver();
			if (!row.getPsnId().equalsIgnoreCase(driver.getPsnId()) && driver.findAlias(row.getPsnId()).isEmpty()) {
				out.add(new DataAuditFinding(Category.DRIVER_NAMES, AMBIGUOUS,
						"Driver " + driver.getPsnId() + " in race " + row.getRace().getId(),
						"The lineup shows '%s', which is no PSN ID of the driver".formatted(row.getPsnId()),
						"Add it as alternative PSN ID, or choose another one in the race lineup"));
			}
		}
	}

    private void auditResultPoints(List<Race> races, List<DataAuditFinding> findings) {
        for (var race : races) {
            if (org.ctc.domain.model.WalkoverScoring.isWalkover(race)) {
                if (!race.getResults().isEmpty()) findings.add(new DataAuditFinding(Category.RESULT_POINTS, AMBIGUOUS,
                        "Race " + race.getId(), "Walkover retains driver results excluded from official driver statistics.",
                        "Review the original results and walkover decision. Preserve historical evidence; do not create substitute driver results."));
                continue;
            }
            auditSharedBonuses(race, findings);
            var scoring = race.getMatchday().getPhase().getRaceScoring();
            for (var result : race.getResults()) {
                var expected = new org.ctc.domain.model.RaceResult(race, result.getDriver(), result.getPosition(),
                        result.getQualiPosition(), result.isFastestLap());
                expected.setDisqualified(result.isDisqualified());
                expected.setOutcome(result.getOutcome());
                expected.setDnfWithoutPoints(result.isDnfWithoutPoints());
                expected.setDsqKeepsPoints(result.isDsqKeepsPoints());
                if (scoring != null && scoring.canParse()) scoringService.calculatePoints(expected, scoring);
                boolean differs = scoring == null || !scoring.canParse() || expected.getPointsRace() != result.getPointsRace()
                        || expected.getPointsQuali() != result.getPointsQuali() || expected.getPointsFl() != result.getPointsFl()
                        || expected.getPointsTotal() != result.getPointsTotal();
                if (differs) findings.add(new DataAuditFinding(Category.RESULT_POINTS, AMBIGUOUS,
                        "Race " + race.getId() + " result " + result.getId(),
                        "Stored result points do not match the phase's current race scoring.",
                        "Review the historical scoring before correcting points. Reopen a decided playoff before changing its results."));
            }
        }
    }

    private static void auditSharedBonuses(Race race, List<DataAuditFinding> findings) {
        var problems = new ArrayList<String>();
        race.getResults().stream().filter(result -> result.shownOutcome().isPlaced()).collect(Collectors.groupingBy(org.ctc.domain.model.RaceResult::getQualiPosition, TreeMap::new, Collectors.counting()))
                .forEach((position, drivers) -> { if (drivers > 1) problems.add(drivers + " drivers share qualifying position " + position); });
        long unplaced = race.getResults().stream().filter(result -> result.shownOutcome().isPlaced() && result.getPosition() < 1).count();
        if (unplaced > 0) problems.add(unplaced + " drivers have no finishing position and are not marked DNS");
        long fastest = race.getResults().stream().filter(org.ctc.domain.model.RaceResult::isFastestLap).count();
        if (fastest > 1) problems.add(fastest + " drivers hold the fastest lap");
        if (!problems.isEmpty()) findings.add(new DataAuditFinding(Category.RESULT_POINTS, AMBIGUOUS,
                "Race " + race.getId(), String.join("; ", problems) + ".",
                "Review the original classification and correct the race in the results editor, which rejects both."));
    }

    private void auditCarPools(List<Race> races, List<DataAuditFinding> findings) {
        for (var season : seasonRepository.findAll()) {
            var problems = new ArrayList<String>();
            boolean frozen = season.getCarPoolState() == CarPoolState.FROZEN;
            if (frozen || !season.getCarPoolEntries().isEmpty()) problems.addAll(carPoolService.preview(season.getId()).problems());
            if (frozen && season.getCarPoolMode() != CarPoolMode.CATEGORY_POOL) problems.add("Fixed mode has a frozen category pool.");
            for (var entry : season.getCarPoolEntries()) {
                if (!frozen && !entry.getMembers().isEmpty()) problems.add("Draft entry '" + entry.getLabel() + "' has snapshot members.");
            }
            if (!problems.isEmpty()) findings.add(new DataAuditFinding(CAR_POOL, AMBIGUOUS,
                    "Season " + season.getDisplayLabel() + " · " + season.getId(), String.join("; ", problems),
                    "Review the pool definitions and saved references. Never recompute a used snapshot."));
        }
        var usage = new HashMap<String, UUID>();
        for (var race : races) {
            var season = race.getMatchday().getSeason();
            var entry = race.getCarPoolEntry();
            var car = race.getCar();
            var problems = new ArrayList<String>();
            boolean bye = race.isBye() || race.getPlayoffMatchup() != null && race.getPlayoffMatchup().isBye();
            boolean selected = entry != null || car != null;
            if (selected && bye) problems.add("A bye cannot select a car or consume a pool entry.");
            if (selected && race.getHomeTeam() == null) problems.add("Configured race has no effective home team.");
            if (entry != null) {
                if (season.getCarPoolMode() != CarPoolMode.CATEGORY_POOL || season.getCarPoolState() != CarPoolState.FROZEN) problems.add("Race references an entry outside a frozen category pool.");
                if (!entry.getSeason().getId().equals(season.getId())) problems.add("Race entry belongs to a different season.");
                if (car == null || entry.getMembers().stream().noneMatch(member -> member.getCar().getId().equals(car.getId()))) problems.add("Race car is not a frozen entry member.");
                if (!bye && race.getHomeTeam() != null) {
                    String key = season.getId() + "/" + race.getHomeTeam().getId() + "/" + entry.getId();
                    var previous = usage.putIfAbsent(key, race.getId());
                    if (previous != null) problems.add("Duplicate entry consumption with race " + previous);
                }
            } else if (season.getCarPoolMode() == CarPoolMode.CATEGORY_POOL && car != null) {
                problems.add("Category race has a car without a pool entry.");
            }
            if (!problems.isEmpty()) findings.add(new DataAuditFinding(CAR_POOL, AMBIGUOUS,
                    "Race " + race.getId(), String.join("; ", problems), "Review the saved selection and its original frozen pool. Do not infer an entry."));
        }
    }

    private void auditCarMetadata(List<DataAuditFinding> findings) {
        for (var car : carRepository.findAll()) {
            Integer year = car.getModelYear();
            Integer proposed = car.getProposedModelYear();
            boolean invalidYear = year != null && (year < 1000 || year > 9999)
                    || proposed != null && (proposed < 1000 || proposed > 9999);
            boolean missingEvidence = year != null && (car.getModelYearSource() == null
                    || car.getModelYearSource().isBlank() || car.getModelYearEvidence() == null
                    || car.getModelYearEvidence().isBlank());
            if (invalidYear || missingEvidence) {
                findings.add(new DataAuditFinding(CAR_METADATA, AMBIGUOUS,
                        "Car %s · %s".formatted(car.getDisplayName(), car.getId()),
                        "Accepted year %s, proposed year %s; invalid year or missing review provenance".formatted(year, proposed),
                        "Review the source evidence and save a four-digit accepted year, or explicitly mark it unknown"));
            }
        }
    }

	/** Every leg grouped by its match and its playoff matchup, with the lineups of every leg. */
	private record Legs(Map<UUID, List<Race>> byMatch, Map<UUID, List<Race>> byMatchup,
			Map<UUID, Map<UUID, RaceLineup>> lineups) {

		Legs(List<Race> races, List<RaceLineup> lineups) {
			this(new HashMap<>(), new HashMap<>(), new HashMap<>());
			for (Race race : races) {
				if (race.getMatch() != null) {
					byMatch.computeIfAbsent(race.getMatch().getId(), ignored -> new ArrayList<>()).add(race);
				}
				if (race.getPlayoffMatchup() != null) {
					byMatchup.computeIfAbsent(race.getPlayoffMatchup().getId(), ignored -> new ArrayList<>()).add(race);
				}
			}
			for (RaceLineup lineup : lineups) {
				this.lineups.computeIfAbsent(lineup.getRace().getId(), ignored -> new HashMap<>())
						.put(lineup.getDriver().getId(), lineup);
			}
		}

		List<Race> of(Match match) {
			return byMatch.getOrDefault(match.getId(), List.of());
		}

		List<Race> of(PlayoffMatchup matchup) {
			return byMatchup.getOrDefault(matchup.getId(), List.of());
		}
	}

    private static void auditTeamPenalties(List<Race> races, List<DataAuditFinding> findings) {
        for (var race : races) {
            var problems = new ArrayList<>(org.ctc.domain.model.RacePenaltyHistory.problems(race));
            if (!race.getPenaltyRevisions().isEmpty() && (race.isBye()
                    || race.getMatch() != null && race.getMatch().getWalkoverTeam() != null
                    || race.getPlayoffMatchup() != null && (race.getPlayoffMatchup().isBye() || race.getPlayoffMatchup().getWalkoverTeam() != null))) {
                problems.add("Penalty history belongs to a bye or walkover");
            }
            if (!problems.isEmpty()) findings.add(new DataAuditFinding(Category.TEAM_PENALTIES, AMBIGUOUS,
                    "Race " + race.getId(), String.join("; ", problems) + "; aggregate comparison skipped for this race",
                    "Review the original correction evidence and recorded participants. Do not rewrite or discard history."));
        }
    }

    private static boolean validPenaltyHistory(List<Race> races) {
        return races.stream().allMatch(race -> org.ctc.domain.model.RacePenaltyHistory.problems(race).isEmpty()
                && race.getResults().stream().allMatch(result -> org.ctc.domain.model.RaceDisqualificationHistory.problems(result).isEmpty()));
    }

    private static void auditDisqualifications(List<Race> races, List<DataAuditFinding> findings) {
        for (var race : races) {
            if (!org.ctc.domain.model.RaceClassification.hasUniqueFinishingPositions(race.getResults()))
                findings.add(new DataAuditFinding(Category.DRIVER_DISQUALIFICATIONS, AMBIGUOUS, "Race " + race.getId(),
                        "Recorded finishing positions are ambiguous or outside 1 to 12.", "Review the original classification before recording a DSQ."));
            for (var result : race.getResults()) {
                var problems = org.ctc.domain.model.RaceDisqualificationHistory.problems(result);
                if (!problems.isEmpty()) findings.add(new DataAuditFinding(Category.DRIVER_DISQUALIFICATIONS, AMBIGUOUS,
                        "Race " + race.getId() + " result " + result.getId(), String.join("; ", problems),
                        "Review the original disqualification evidence. Do not rewrite or discard history."));
            }
        }
    }

	private void auditMatchAggregates(List<Match> matches, Legs legs, List<DataAuditFinding> out) {
		for (Match match : matches) {
            if (match.getWalkoverTeam() != null && (match.getHomeScore() != null || match.getAwayScore() != null))
                out.add(new DataAuditFinding(STALE_AGGREGATE, AMBIGUOUS, describe(match), "Walkover has saved numeric scores; official scoring uses team-only walkover points.", "Review the original decision and stored scores without rewriting publication evidence."));
			if (match.isBye() || match.getWalkoverTeam() != null || match.getHomeTeam() == null) {
				continue;
			}
			if (!validPenaltyHistory(legs.of(match))) continue;
			int[] totals = scoringService.legTotals(legs.of(match), match.getHomeTeam().getId(), legs.lineups());
			auditAggregate(describe(match), totals, match.getHomeScore(), match.getAwayScore(), false, out);
		}
	}

	private void auditPlayoffAggregates(List<PlayoffMatchup> matchups, Legs legs, List<DataAuditFinding> out) {
		for (PlayoffMatchup matchup : matchups) {
			if (matchup.isBye() || matchup.getWalkoverTeam() != null || matchup.getTeam1() == null) {
				continue;
			}
			if (!validPenaltyHistory(legs.of(matchup))) continue;
			int[] totals = scoringService.legTotals(legs.of(matchup), matchup.getTeam1().getId(), legs.lineups());
			auditAggregate(describe(matchup), totals, matchup.getHomeScore(), matchup.getAwayScore(),
					matchup.getWinner() != null, out);
		}
	}

	private static void auditAggregate(String subject, int[] legs, Integer home, Integer away, boolean decided,
			List<DataAuditFinding> out) {
		if (legs != null && (!Objects.equals(home, legs[0]) || !Objects.equals(away, legs[1]))) {
			String evidence = "Stored %s, the scored races give %d:%d".formatted(score(home, away), legs[0], legs[1]);
			if (decided) {
				out.add(new DataAuditFinding(STALE_AGGREGATE, AMBIGUOUS, subject, evidence + "; the matchup is decided",
						"Decide whether to reopen the matchup; recomputing it may change the winner"));
			} else {
				out.add(new DataAuditFinding(STALE_AGGREGATE, RECONSTRUCTIBLE, subject, evidence,
						"Recompute the stored totals from the races"));
			}
		} else if (legs == null && (home != null || away != null)) {
			out.add(new DataAuditFinding(STALE_AGGREGATE, AMBIGUOUS, subject,
					"Stored %s without any scored race (quick score or legacy result)".formatted(score(home, away)),
					"Confirm the result and enter its race results, or clear the stored totals"));
		}
	}

    static List<DataAuditFinding> auditActiveSeasons(List<org.ctc.domain.model.Season> seasons) {
        var active = seasons.stream().filter(org.ctc.domain.model.Season::isActive).toList();
        if (active.size() <= 1) return List.of();
        return List.of(new DataAuditFinding(Category.SEASON_CONFIGURATION, AMBIGUOUS,
                "Active seasons " + active.stream().map(season -> season.getId().toString()).toList(),
                "More than one season is active; the current season cannot be selected uniquely.",
                "Review which season should be current and deactivate the other seasons."));
    }

	private static DataAuditFinding invalidStreamLink(String subject, String page) {
		return new DataAuditFinding(Category.BROADCASTS, AMBIGUOUS, subject,
				"The stored stream link is no http or https address, so neither the website nor Discord posts show it",
				"Enter the full address on the " + page + " or clear the field");
	}

	private void auditPairings(List<Match> matches, List<DataAuditFinding> out) {
		Map<String, List<Match>> byPairing = new LinkedHashMap<>();
		Set<String> byes = new HashSet<>();
		Set<String> open = new HashSet<>();
		for (Match match : matches) {
            if (!org.ctc.domain.model.MatchWalkoverRules.valid(
                    match.getWalkoverTeam() == null ? null : match.getWalkoverTeam().getId(),
                    match.getHomeTeam() == null ? null : match.getHomeTeam().getId(),
                    match.getAwayTeam() == null ? null : match.getAwayTeam().getId(), match.isBye())) {
                out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(match),
                        "The match walkover is a bye or does not identify one of its direct participants",
                        "Review the original forfeiture decision and correct the marker explicitly. Do not infer a team."));
            }
			if (match.isBye() && match.getHomeTeam() != null && match.getMatchday().getPhase().getFormat() != SeasonFormat.SWISS
					&& !byes.add(match.getMatchday().getId() + "|" + match.getHomeTeam().getId())) {
				out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(match),
						match.getHomeTeam().getShortName() + " has more than one bye on this matchday",
						"Keep one bye and delete the other; each one counts as a win in the standings"));
			}
			if (!match.isBye() && match.getHomeTeam() != null && match.getAwayTeam() == null
					&& !open.add(match.getMatchday().getId() + "|" + match.getHomeTeam().getId())) {
				out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(match),
						match.getHomeTeam().getShortName() + " has more than one match without an opponent on this matchday",
						"Keep one match and delete the other, or enter the opponents"));
			}
			if (match.getHomeTeam() == null || match.getAwayTeam() == null) {
				continue;
			}
			if (!match.isBye() && match.getHomeTeam().getId().equals(match.getAwayTeam().getId())) {
				out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(match),
						"The match pairs " + match.getHomeTeam().getShortName() + " with itself",
						"Re-import the scorecard with both team blocks or correct the pairing. Do not guess the opponent."));
			}
			String key = match.getMatchday().getId() + "|"
					+ pairKey(match.getHomeTeam().getId(), match.getAwayTeam().getId());
			byPairing.computeIfAbsent(key, ignored -> new ArrayList<>()).add(match);
		}
		for (List<Match> pairing : byPairing.values()) {
			if (pairing.size() < 2) {
				continue;
			}
			Match first = pairing.getFirst();
			boolean reversed = pairing.stream()
					.anyMatch(match -> !match.getHomeTeam().getId().equals(first.getHomeTeam().getId()));
			out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(first),
					"%d matches for one pairing on this matchday%s: %s".formatted(pairing.size(),
							reversed ? ", in both orientations" : "", ids(pairing, Match::getId)),
					"Decide which match keeps the races and results, and merge the others into it"));
		}
	}

	private void auditPlayoffTieBreaks(List<PlayoffMatchup> matchups, List<DataAuditFinding> out) {
		for (PlayoffMatchup matchup : matchups) {
			if (!matchup.isDecidedByTieBreak()) continue;
			var phase = matchup.getRound().getPlayoff().getPhase();
			var winner = matchup.getWinner();
			if (winner == null || !TieBreakRules.valid(phase.isTieBreakRaceWinner(), winner.getId(),
					matchup.getTeam1() == null ? null : matchup.getTeam1().getId(),
					matchup.getTeam2() == null ? null : matchup.getTeam2().getId(),
					matchup.getHomeScore(), matchup.getAwayScore(), matchup.isBye(),
					matchup.getWalkoverTeam() == null ? null : matchup.getWalkoverTeam().getId())) {
				out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, describe(matchup),
						"The tie-break decision breaks the rule: it needs a tied, played matchup with a participant winner in a phase with the tie-break rule",
						"Review the matchup and reopen it to decide again."));
				continue;
			}
			var possible = TieBreakRule.possibleDecidingLegs(raceRepository.findByPlayoffMatchupId(matchup.getId())).stream()
					.flatMap(leg -> scoringService.tieBreakDecision(List.of(leg), matchup.getTeam1().getId()).stream())
					.map(decision -> decision.side() == TieBreakRule.Side.HOME ? matchup.getTeam1() : matchup.getTeam2()).toList();
			if (!possible.isEmpty() && possible.stream().noneMatch(team -> team.getId().equals(winner.getId()))) {
				out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, describe(matchup),
						"The tie-break winner differs from the winner of the deciding race",
						"Reopen the matchup and determine the winner again."));
			}
		}
	}

	private void auditTieBreaks(List<Match> matches, List<DataAuditFinding> out) {
		for (Match match : matches) {
			var phase = match.getMatchday().getPhase();
			var winner = match.getTieBreakWinner();
			boolean tied = match.getHomeScore() != null && match.getHomeScore().equals(match.getAwayScore())
					&& !match.isBye() && match.getWalkoverTeam() == null;
			if (!TieBreakRules.valid(phase.isTieBreakRaceWinner(), winner == null ? null : winner.getId(),
					match.getHomeTeam() == null ? null : match.getHomeTeam().getId(),
					match.getAwayTeam() == null ? null : match.getAwayTeam().getId(),
					match.getHomeScore(), match.getAwayScore(), match.isBye(),
					match.getWalkoverTeam() == null ? null : match.getWalkoverTeam().getId())) {
				out.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(match),
						"The stored tie-break winner breaks the rule: it needs a tied, played pairing in a phase with the tie-break rule",
						"Review the match result and correct the scores or the tie-break winner explicitly."));
				continue;
			}
			if (!tied || !phase.isTieBreakRaceWinner()) continue;
			var expected = scoringService.tieBreakDecision(raceRepository.findByMatchId(match.getId()), match.getHomeTeam().getId())
					.map(decision -> decision.side() == TieBreakRule.Side.HOME ? match.getHomeTeam() : match.getAwayTeam());
			if (winner == null) {
				out.add(new DataAuditFinding(PAIRING, expected.isPresent() ? RECONSTRUCTIBLE : UNDETERMINABLE, describe(match),
						"A tied match without a tie-break winner in a phase with the tie-break rule",
						expected.isPresent() ? "Save the results of the deciding race again to store the tie-break winner."
								: "Enter driver results for at least one race; do not invent a winner."));
			} else if (expected.isPresent() && !expected.get().getId().equals(winner.getId())) {
				out.add(new DataAuditFinding(PAIRING, RECONSTRUCTIBLE, describe(match),
						"The stored tie-break winner differs from the winner of the deciding race",
						"Save the results of the deciding race again to recompute the tie-break winner."));
			}
		}
	}

    private static void auditSwissRounds(List<Matchday> days, List<Match> matches, List<PhaseTeam> roster, List<DataAuditFinding> out) {
        for (var day : days) {
            var phase=day.getPhase();
            if (phase.getFormat()!=org.ctc.domain.model.SeasonFormat.SWISS) continue;
            var members=roster.stream().filter(row -> phase.getId().equals(row.getPhase().getId()))
                    .filter(row -> phase.getLayout()!=org.ctc.domain.model.PhaseLayout.GROUPS
                            || Objects.equals(day.getGroup()==null?null:day.getGroup().getId(),row.getGroup()==null?null:row.getGroup().getId())).toList();
            var places=org.ctc.domain.model.SwissRoundRoster.from(phase.getSeason(),members).places();
            var pairings=matches.stream().filter(match -> day.getId().equals(match.getMatchday().getId())).toList();
            var rows=new ArrayList<org.ctc.domain.model.SwissRoundRules.Row>();
            for (int i=0;i<pairings.size();i++) {
                var match=pairings.get(i);
                rows.add(new org.ctc.domain.model.SwissRoundRules.Row(i,match.getHomeTeam()==null?null:match.getHomeTeam().getId(),
                        match.getAwayTeam()==null?null:match.getAwayTeam().getId(),match.isBye()));
            }
            for (var issue : org.ctc.domain.model.SwissRoundRules.validate(places,rows))
                out.add(new DataAuditFinding(PAIRING,AMBIGUOUS,"Swiss round " + day.getId(),issue.message(),
                        "Review the actual historical round in Swiss round maintenance. Preserve results and permanent history."));
        }
    }

	private static void auditHomeTracks(List<Race> races, List<DataAuditFinding> out) {
		Map<String, Race> used = new HashMap<>();
		for (Race race : races) {
			if (race.getTrack() == null || race.getHomeTeam() == null || race.isBye() || !race.getMatchday().getSeason().limitsHomeSelections()
					|| race.getPlayoffMatchup() != null && race.getPlayoffMatchup().isBye()) continue;
			Race earlier = used.putIfAbsent(race.getMatchday().getSeason().getId() + "|" + race.getHomeTeam().getId() + "|"
					+ race.getTrack().getId(), race);
			if (earlier != null) {
				out.add(new DataAuditFinding(RACE_SETTINGS, AMBIGUOUS, describe(race),
						"%s uses %s at home more than once this season, also in race %s".formatted(team(race.getHomeTeam()),
								race.getTrack().getName(), earlier.getId()),
						"Review the original track choices of both races"));
			}
		}
	}

	private static void auditLegs(List<Race> races, Map<Category, List<DataAuditFinding>> out) {
		for (Race race : races) {
            var settings = race.getSettings();
            if (settings != null && (settings.getTimeProgressionMode() == null
                    || settings.getTimeProgressionMode() == TimeProgressionMode.EQUAL_CONDITIONS
                        && settings.getTimeProgressionMultiplier() != null
                    || settings.getTimeProgressionMultiplier() != null && settings.getTimeProgressionMultiplier() < 0)) {
                out.get(RACE_SETTINGS).add(new DataAuditFinding(RACE_SETTINGS, AMBIGUOUS, describe(race),
                        "Time progression mode %s with multiplier %s".formatted(
                                settings.getTimeProgressionMode(), settings.getTimeProgressionMultiplier()),
                        "Choose Equal Conditions with no multiplier, or a nonnegative numeric multiplier"));
            }
			Match match = race.getMatch();
			if (match != null && race.getPlayoffMatchup() != null && !sameContest(match, race.getPlayoffMatchup())) {
				out.get(PHASE_GROUP).add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(race),
						"The race belongs to match %s and to playoff matchup %s, which differ in phase or teams"
								.formatted(match.getId(), race.getPlayoffMatchup().getId()),
						"Decide which of the two the race belongs to"));
			}
			if (match != null && !match.getMatchday().getId().equals(race.getMatchday().getId())) {
				out.get(PHASE_GROUP).add(new DataAuditFinding(PHASE_GROUP, RECONSTRUCTIBLE, describe(race),
						"The race is on matchday '%s', its match on '%s'".formatted(race.getMatchday().getLabel(),
								match.getMatchday().getLabel()),
						"Move the race to the matchday of its match"));
			}
			if (race.getPlayoffMatchup() != null && !race.getMatchday().getPhase().getId()
					.equals(race.getPlayoffMatchup().getRound().getPlayoff().getPhase().getId())) {
				out.get(PHASE_GROUP).add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(race),
						"The playoff race is on matchday '%s' of phase %s, not in the playoff's phase".formatted(
								race.getMatchday().getLabel(), phaseName(race.getMatchday().getPhase())),
						"Decide which matchday of the playoff phase the race belongs to"));
			}
			if (match != null && race.hasTeamOverrides() && !overridesSwapMatchTeams(race, match)) {
				out.get(PAIRING).add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(race),
						"Race orientation %s vs %s, the match is %s vs %s".formatted(team(race.getHomeTeam()),
								team(race.getAwayTeam()), team(match.getHomeTeam()), team(match.getAwayTeam())),
						"Decide the race's orientation; an overridden race names the match teams swapped"));
			}
		}
	}

	/** An imported playoff leg carries both links; they agree when the match mirrors the matchup. */
	private static boolean sameContest(Match match, PlayoffMatchup matchup) {
		boolean samePhase = match.getMatchday().getPhase().getId()
				.equals(matchup.getRound().getPlayoff().getPhase().getId());
		boolean sameTeams = sameTeam(match.getHomeTeam(), matchup.getTeam1()) && sameTeam(match.getAwayTeam(), matchup.getTeam2())
				|| sameTeam(match.getHomeTeam(), matchup.getTeam2()) && sameTeam(match.getAwayTeam(), matchup.getTeam1());
		return samePhase && sameTeams;
	}

	private static boolean overridesSwapMatchTeams(Race race, Match match) {
		return sameTeam(race.getHomeTeam(), match.getAwayTeam())
				&& sameTeam(race.getAwayTeam(), match.getHomeTeam());
	}

	private void auditPhaseGroups(List<Match> matches, List<PhaseTeam> phaseTeams, List<DataAuditFinding> out) {
		var matchdays = matchdayRepository.findAllForBackup();
		for (Matchday matchday : matchdays) {
			matchdays.stream().takeWhile(earlier -> earlier != matchday).filter(matchday::sharesSortOrderWith).findFirst()
					.ifPresent(earlier -> out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(matchday),
							"The matchday has sort order %d like '%s', so graphics cannot tell which came first"
									.formatted(matchday.getSortIndex(), earlier.getLabel()),
							"Edit the matchdays and number them in the order they were driven")));
			if (matchday.getGroup() != null && !matchday.getGroup().getPhase().getId().equals(matchday.getPhase().getId())) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(matchday),
						"Group '%s' belongs to phase %s, the matchday to phase %s".formatted(matchday.getGroup().getName(),
								phaseName(matchday.getGroup().getPhase()), phaseName(matchday.getPhase())),
						"Assign the matchday to a group of its own phase"));
			} else if (matchday.getGroup() == null && matchday.getPhase().getLayout() == PhaseLayout.GROUPS
					&& matchday.getPhase().getFormat() == SeasonFormat.SWISS
					&& !matchday.getPhase().getGroups().isEmpty()) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(matchday),
						"The Swiss round of phase %s has no group, so the round editor skips it"
								.formatted(phaseName(matchday.getPhase())),
						"Edit the matchday and choose its group"));
			} else if (matchday.getGroup() != null && matchday.getPhase().getFormat() != SeasonFormat.SWISS) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(matchday),
						"The matchday belongs to group '%s' only, although all groups of phase %s share their matchdays"
								.formatted(matchday.getGroup().getName(), phaseName(matchday.getPhase())),
						"Move its matches to the matchday of the same name and delete it, or keep it when its picks or posts must stay"));
			}
		}
		Map<UUID, Map<UUID, PhaseTeam>> rosters = new HashMap<>();
		for (PhaseTeam phaseTeam : phaseTeams) {
			rosters.computeIfAbsent(phaseTeam.getPhase().getId(), ignored -> new HashMap<>())
					.put(phaseTeam.getTeam().getId(), phaseTeam);
			String subject = "Roster place of %s in %s".formatted(team(phaseTeam.getTeam()), phaseName(phaseTeam.getPhase()));
			if (phaseTeam.getGroup() != null && !phaseTeam.getGroup().getPhase().getId().equals(phaseTeam.getPhase().getId())) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, subject,
						"Group '%s' belongs to phase %s".formatted(phaseTeam.getGroup().getName(),
								phaseName(phaseTeam.getGroup().getPhase())),
						"Assign the place to a group of its own phase"));
			}
			boolean inSeason = phaseTeam.getPhase().getSeason().getSeasonTeams().stream()
					.anyMatch(seasonTeam -> seasonTeam.getTeam().getId().equals(phaseTeam.getTeam().getId()));
			if (!inSeason) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, subject,
						"The team does not take part in season '%s'".formatted(phaseTeam.getPhase().getSeason().getName()),
						"Add the team to the season or remove its roster place"));
			}
		}
		Set<UUID> phasesWithoutRoster = new HashSet<>();
		Map<UUID, Map<UUID, UUID>> successions = new HashMap<>();
		for (Match match : matches) {
			SeasonPhase phase = match.getMatchday().getPhase();
			if (phase.isBracket()) {
				continue;
			}
			Map<UUID, PhaseTeam> roster = rosters.get(phase.getId());
			if (roster == null) {
				if (phasesWithoutRoster.add(phase.getId())) {
					out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, "Phase " + phaseName(phase),
							"The phase has matches but no team roster, so its standings are empty",
							"Decide which teams belong to the phase"));
				}
				continue;
			}
			Map<UUID, UUID> succession = successions.computeIfAbsent(phase.getSeason().getId(),
					ignored -> phase.getSeason().buildSuccessionMap());
			PhaseTeam homePlace = place(roster, succession, match.getHomeTeam());
			PhaseTeam awayPlace = place(roster, succession, match.getAwayTeam());
			if (homePlace != null && awayPlace != null && homePlace.getGroup() != null && awayPlace.getGroup() != null
					&& !homePlace.getGroup().getId().equals(awayPlace.getGroup().getId())) {
				out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(match),
						"%s and %s play in different groups, so only the table of group '%s' counts the match".formatted(
								team(match.getHomeTeam()), team(match.getAwayTeam()), homePlace.getGroup().getName()),
						"Decide the group of both teams, or correct the pairing"));
				continue;
			}
			for (Team team : new Team[] {match.getHomeTeam(), match.getAwayTeam()}) {
				if (team == null) {
					continue;
				}
				UUID counted = succession.getOrDefault(team.getId(), team.getId());
				PhaseTeam place = roster.get(counted);
				if (place == null && !counted.equals(team.getId()) && roster.containsKey(team.getId())) {
					continue;
				}
				if (place == null) {
					String effect = team == match.getHomeTeam() ? "so the standings skip the match"
							: "so the standings count the match only for " + team(match.getHomeTeam());
					out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(match),
							"%s is not on the roster of phase %s, %s".formatted(team(team), phaseName(phase), effect),
							"Add the team to the phase roster, or move the match to the phase it belongs to"));
				} else if (match.getMatchday().getGroup() != null && (place.getGroup() == null
						|| !place.getGroup().getId().equals(match.getMatchday().getGroup().getId()))) {
					out.add(new DataAuditFinding(PHASE_GROUP, AMBIGUOUS, describe(match),
							"%s plays in group '%s', the matchday is in group '%s'".formatted(team(team),
									place.getGroup() == null ? "none" : place.getGroup().getName(),
									match.getMatchday().getGroup().getName()),
							"Decide the team's group, or move the match to a matchday of that group"));
				}
			}
		}
	}

	private static PhaseTeam place(Map<UUID, PhaseTeam> roster, Map<UUID, UUID> succession, Team team) {
		return team == null ? null : roster.get(succession.getOrDefault(team.getId(), team.getId()));
	}

	private static void auditSuccession(List<SeasonTeam> seasonTeams, List<PhaseTeam> phaseTeams,
			List<DataAuditFinding> out) {
		Map<UUID, SeasonTeam> byId = seasonTeams.stream().collect(Collectors.toMap(SeasonTeam::getId, Function.identity()));
		Set<UUID> inCycle = new HashSet<>();
		Set<UUID> reachesCycle = new HashSet<>();
		for (SeasonTeam start : seasonTeams) {
			List<UUID> path = new ArrayList<>();
			SeasonTeam current = start;
			while (current != null && !path.contains(current.getId()) && !inCycle.contains(current.getId())
					&& !reachesCycle.contains(current.getId())) {
				path.add(current.getId());
				current = current.getSuccessor() == null ? null : byId.get(current.getSuccessor().getId());
			}
			if (current != null) {
				reachesCycle.addAll(path);
			}
			if (current != null && path.contains(current.getId())) {
				List<UUID> cycle = path.subList(path.indexOf(current.getId()), path.size());
				inCycle.addAll(cycle);
				out.add(new DataAuditFinding(SUCCESSION, AMBIGUOUS, describe(current),
						"Succession cycle: " + cycle.stream().map(id -> team(byId.get(id).getTeam()))
								.collect(Collectors.joining(" → ")) + " → " + team(current.getTeam()),
						"Decide which team of the cycle is the active one"));
			}
		}
		Map<UUID, List<SeasonTeam>> predecessors = new LinkedHashMap<>();
		for (SeasonTeam seasonTeam : seasonTeams) {
			SeasonTeam successor = seasonTeam.getSuccessor();
			if (successor == null) {
				continue;
			}
			predecessors.computeIfAbsent(successor.getId(), ignored -> new ArrayList<>()).add(seasonTeam);
			if (!successor.getSeason().getId().equals(seasonTeam.getSeason().getId())) {
				out.add(new DataAuditFinding(SUCCESSION, AMBIGUOUS, describe(seasonTeam),
						"The successor %s belongs to season '%s'".formatted(team(successor.getTeam()),
								successor.getSeason().getName()),
						"Decide the successor within the same season"));
			}
			if (!reachesCycle.contains(seasonTeam.getId())) {
				auditReplacedPlaces(seasonTeam, phaseTeams, out);
			}
		}
		predecessors.forEach((successorId, replaced) -> {
			if (replaced.size() > 1) {
				out.add(new DataAuditFinding(SUCCESSION, AMBIGUOUS, describe(byId.get(successorId)),
						"%d teams are replaced by this team: %s".formatted(replaced.size(),
								replaced.stream().map(seasonTeam -> team(seasonTeam.getTeam())).collect(Collectors.joining(", "))),
						"Decide which predecessor the team replaces"));
			}
		});
	}

	private static void auditReplacedPlaces(SeasonTeam replaced, List<PhaseTeam> phaseTeams, List<DataAuditFinding> out) {
		Team active = replaced.getActiveSeasonTeam().getTeam();
		for (PhaseTeam place : phaseTeams) {
			if (!place.getTeam().getId().equals(replaced.getTeam().getId())
					|| !place.getPhase().getSeason().getId().equals(replaced.getSeason().getId())) {
				continue;
			}
			boolean activeHoldsPlace = phaseTeams.stream().anyMatch(other -> other.getPhase().getId()
					.equals(place.getPhase().getId()) && other.getTeam().getId().equals(active.getId()));
			if (activeHoldsPlace) {
				out.add(new DataAuditFinding(SUCCESSION, AMBIGUOUS, describe(replaced),
						"Both the replaced team and its successor %s hold a place in phase %s".formatted(team(active),
								phaseName(place.getPhase())),
						"Decide which place stays; the replaced team's matches count for the successor"));
			} else {
				out.add(new DataAuditFinding(SUCCESSION, RECONSTRUCTIBLE, describe(replaced),
						"The replaced team still holds the place in phase %s".formatted(phaseName(place.getPhase())),
						"Move the place to the successor " + team(active)));
			}
		}
	}

	private static void auditSeedNumbers(List<PlayoffSeed> seeds, List<DataAuditFinding> out) {
		seeds.stream().filter(seed -> !PlayoffSeedingService.isValidSeed(seed.getSeed())).forEach(seed -> out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS,
				"Seed of %s in %s · %s".formatted(seed.getTeam().getShortName(), seed.getPlayoff().getName(), seed.getId()),
				"The seed number is %d, not between 1 and %d".formatted(seed.getSeed(), PlayoffSeedingService.HIGHEST_SEED),
				"Enter the right number on the seeding page of the bracket")));
	}

	private static void auditPlayoffs(List<PlayoffMatchup> matchups, Legs legs, List<DataAuditFinding> out) {
		Map<String, List<PlayoffMatchup>> byPosition = new LinkedHashMap<>();
		for (PlayoffMatchup matchup : matchups) {
			byPosition.computeIfAbsent(matchup.getRound().getId() + "|" + matchup.getBracketPosition(),
					ignored -> new ArrayList<>()).add(matchup);
			auditDecision(matchup, legs, out);
			auditAdvancement(matchup, out);
		}
		auditFirstRoundSlots(matchups, out);
		byPosition.values().stream().filter(same -> same.size() > 1).forEach(same -> out.add(new DataAuditFinding(
				PLAYOFF, AMBIGUOUS, describe(same.getFirst()),
				"%d matchups share this bracket position: %s".formatted(same.size(), ids(same, PlayoffMatchup::getId)),
				"Decide which matchup holds the position")));
	}

	private static void auditFirstRoundSlots(List<PlayoffMatchup> matchups, List<DataAuditFinding> out) {
		Map<String, PlayoffMatchup> seated = new HashMap<>();
		for (PlayoffMatchup matchup : matchups) {
			if (matchup.getRound().getRoundIndex() != 0) continue;
			for (Team team : java.util.Arrays.asList(matchup.getTeam1(), matchup.getTeam2())) {
				if (team == null) continue;
				PlayoffMatchup earlier = seated.putIfAbsent(matchup.getRound().getPlayoff().getId() + "|" + team.getId(), matchup);
				if (earlier != null) {
					out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, describe(matchup),
							"%s holds more than one first-round slot, the other in matchup %s".formatted(team(team), earlier.getId()),
							"Decide which slot the team holds and seed the missing team"));
				}
			}
		}
	}

	private static void auditDecision(PlayoffMatchup matchup, Legs legs, List<DataAuditFinding> out) {
		Team winner = matchup.getWinner();
		String subject = describe(matchup);
		if (matchup.isBye() && (matchup.getTeam1() != null && matchup.getTeam2() != null || !legs.of(matchup).isEmpty())) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"Marked as a bye but has two teams or scheduled races",
					"Decide whether the matchup is a bye or a played matchup"));
		}
		if (matchup.getWalkoverTeam() != null && !isParticipant(matchup, matchup.getWalkoverTeam())) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"The forfeiting team %s is not a participant".formatted(team(matchup.getWalkoverTeam())),
					"Decide which participant forfeited"));
		}
		if (matchup.isNotPlayed() && (winner != null || matchup.isBye() || matchup.getWalkoverTeam() != null || !matchup.isReady()
				|| matchup.getRound().getBestPlace() == 1 || matchup.getRound().getMatchups().size() != 1 || !legs.of(matchup).isEmpty())) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"Marked as not played but is no placement match of two teams without races and decision",
					"Decide whether the match was played"));
		}
		if (winner == null) {
			return;
		}
		if (!isParticipant(matchup, winner)) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"The winner %s is neither %s nor %s".formatted(team(winner), team(matchup.getTeam1()),
							team(matchup.getTeam2())),
					"Decide the winner among the participants"));
			return;
		}
		if (matchup.getDecisionHistory() == null) {
			out.add(new DataAuditFinding(PLAYOFF, UNDETERMINABLE, subject,
					"Decided for %s at %s before decisions were recorded; outcome type and reason are unknown".formatted(
							team(winner), score(matchup.getHomeScore(), matchup.getAwayScore())),
					"Keep the recorded winner; add a reason only from league records"));
			return;
		}
		boolean regular = !matchup.isBye() && matchup.getWalkoverTeam() == null;
		boolean noReason = matchup.getDecisionReason() == null || matchup.getDecisionReason().isBlank();
		if (regular && noReason && matchup.getHomeScore() != null && matchup.getAwayScore() != null
				&& !sameTeam(winner, leader(matchup)) && !matchup.isDecidedByTieBreak()) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"The winner %s does not lead %s and no reason is recorded".formatted(team(winner),
							score(matchup.getHomeScore(), matchup.getAwayScore())),
					"Record the reason for the decision, or reopen the matchup"));
		}
	}

	private static void auditAdvancement(PlayoffMatchup matchup, List<DataAuditFinding> out) {
		int bestPlace = matchup.getRound().getBestPlace();
		auditAdvancement(matchup, "winner", matchup.getWinner(), matchup.getNextMatchup(), bestPlace, out);
		auditAdvancement(matchup, "loser", matchup.getLoser(), matchup.getLoserNextMatchup(),
				bestPlace + matchup.getRound().getMatchups().size(), out);
	}

	private static void auditAdvancement(PlayoffMatchup matchup, String role, Team advancing, PlayoffMatchup next,
			int nextBestPlace, List<DataAuditFinding> out) {
		if (next == null) {
			return;
		}
		String subject = describe(matchup);
		var round = matchup.getRound();
		var nextRound = next.getRound();
		if (nextRound.getRoundIndex() <= round.getRoundIndex() || nextRound.getBestPlace() != nextBestPlace
				|| nextRound.getMatchups().size() * 2 != round.getMatchups().size()) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"Its %s goes to %s, which is not in the following round".formatted(role, describe(next)),
					"Decide which matchup of the following round it feeds"));
		}
		Team slot = next.getSlot(matchup.feedsFirstSlot());
		boolean decided = matchup.getWinner() != null;
		if (advancing != null && slot == null) {
			out.add(new DataAuditFinding(PLAYOFF, RECONSTRUCTIBLE, subject,
					"The %s %s has not advanced to %s".formatted(role, team(advancing), describe(next)),
					"Place %s in the slot of %s that this matchup feeds".formatted(team(advancing), describe(next))));
		} else if (advancing != null && !sameTeam(slot, advancing)) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"The %s is %s, but %s holds the slot of %s that this matchup feeds".formatted(role, team(advancing),
							team(slot), describe(next)),
					"Decide which team advances"));
		} else if (advancing == null && decided && slot != null) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"%s holds the slot of %s although this matchup has no %s".formatted(team(slot), describe(next), role),
					"Clear the slot, or correct this matchup"));
		} else if (!decided && slot != null && (matchup.getTeam1() != null || matchup.getTeam2() != null)) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"%s holds the slot of %s that this undecided matchup feeds".formatted(team(slot), describe(next)),
					"Decide this matchup first, or clear the slot"));
		}
		if (!decided && next.getWinner() != null) {
			out.add(new DataAuditFinding(PLAYOFF, AMBIGUOUS, subject,
					"The following matchup %s is decided while this one is not".formatted(describe(next)),
					"Decide this matchup, or reopen the following one"));
		}
	}

	private static Team leader(PlayoffMatchup matchup) {
		int compare = Integer.compare(matchup.getHomeScore(), matchup.getAwayScore());
		return compare > 0 ? matchup.getTeam1() : compare < 0 ? matchup.getTeam2() : null;
	}

	private static boolean isParticipant(PlayoffMatchup matchup, Team team) {
		return sameTeam(team, matchup.getTeam1()) || sameTeam(team, matchup.getTeam2());
	}

	private static boolean sameTeam(Team a, Team b) {
		return a != null && b != null && a.getId().equals(b.getId());
	}

	private static String pairKey(UUID a, UUID b) {
		return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
	}

	private static <T> String ids(List<T> entities, Function<T, UUID> id) {
		return entities.stream().map(id).map(String::valueOf).collect(Collectors.joining(", "));
	}

	private static String score(Integer home, Integer away) {
		return (home == null ? "–" : home) + ":" + (away == null ? "–" : away);
	}

	private static String team(Team team) {
		return team == null ? "no team" : team.getShortName();
	}

	private static String phaseName(SeasonPhase phase) {
		String name = phase.getLabel() != null ? phase.getLabel() : phase.getPhaseType().name();
		return "'%s' (%s)".formatted(name, phase.getSeason().getName());
	}

	private static String describe(Match match) {
		return "Match %s vs %s, %s · %s".formatted(team(match.getHomeTeam()), team(match.getAwayTeam()),
				describe(match.getMatchday()), match.getId());
	}

	private static String describe(Matchday matchday) {
		return "matchday '%s' of %s".formatted(matchday.getLabel(), phaseName(matchday.getPhase()));
	}

	private static String describe(Race race) {
		return "Race %s on %s".formatted(race.getId(), describe(race.getMatchday()));
	}

	private static String describe(PlayoffMatchup matchup) {
		return "Playoff '%s', %s, position %d · %s".formatted(matchup.getRound().getPlayoff().getName(),
				matchup.getRound().getLabel(), matchup.getBracketPosition(), matchup.getId());
	}

	private static String describe(SeasonTeam seasonTeam) {
		return "%s in season '%s'".formatted(team(seasonTeam.getTeam()), seasonTeam.getSeason().getName());
	}
}
