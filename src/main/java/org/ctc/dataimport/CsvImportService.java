package org.ctc.dataimport;

import static org.ctc.util.LogSanitizer.sanitize;
import static org.springframework.util.StringUtils.hasText;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.dataimport.exception.ImportRejectedException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.*;
import org.ctc.domain.repository.*;
import org.ctc.domain.service.DriverOrganisationRule;
import org.ctc.domain.service.MatchService;
import org.ctc.domain.service.PlayoffDecisionGuard;
import org.ctc.domain.service.PlayoffService;
import org.ctc.domain.service.RaceResultsSavedEvent;
import org.ctc.domain.service.ScoringService;
import org.ctc.domain.service.RaceSelectionConcurrency;
import org.ctc.domain.service.SeasonPhaseService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class CsvImportService {

	private final DriverMatchingService driverMatchingService;
	private final DriverRepository driverRepository;
	private final SeasonRepository seasonRepository;
	private final SeasonDriverRepository seasonDriverRepository;
	private final MatchdayRepository matchdayRepository;
	private final MatchRepository matchRepository;
	private final RaceRepository raceRepository;
	private final PlayoffMatchupRepository playoffMatchupRepository;
	private final PlayoffRepository playoffRepository;
	private final PlayoffService playoffService;
	private final MatchService matchService;
	private final ScoringService scoringService;
	private final RaceLineupRepository raceLineupRepository;
	private final PsnAliasRepository psnAliasRepository;
	private final SeasonPhaseService seasonPhaseService;
	private final org.ctc.domain.service.MatchGroupService matchGroups;
    private final org.ctc.domain.service.IncidentLifecycleGuard incidentGuard;
    private final org.ctc.domain.service.RacePenaltyLifecycleGuard penaltyGuard;
    private final org.ctc.domain.service.RaceDisqualificationLifecycleGuard disqualificationGuard;
    private final org.ctc.domain.service.PickLifecycleGuard pickGuard;
    private final ApplicationEventPublisher eventPublisher;
    private final DriverOrganisationRule organisations;

	/**
	 * Returns all seasons for the import form.
	 */
	public List<Season> getAllSeasons() {
		return seasonRepository.findAll();
	}

	/**
	 * Returns playoff matchups for all seasons that have playoffs (for the import form dropdown).
	 */
	public List<PlayoffMatchupDto> getPlayoffMatchups() {
		List<PlayoffMatchupDto> matchups = new ArrayList<>();
		for (var season : seasonRepository.findAll()) {
			playoffRepository.findAllBySeasonId(season.getId()).forEach(playoff -> {
				var playoffMatchups = playoffMatchupRepository.findByRoundPlayoffId(playoff.getId());
				for (var matchup : playoffMatchups) {
					if (matchup.isReady() && !matchup.isSettled()) {
						matchups.add(new PlayoffMatchupDto(
								matchup.getId(),
								season.getDisplayLabel(),
								matchup.getRound().getLabel(),
								matchup.getTeam1().getShortName(),
								matchup.getTeam2().getShortName()
						));
					}
				}
			});
		}
		return matchups;
	}

	/** The matchup as the import page lists it, also when it is decided. */
	@Transactional(readOnly = true)
	public Optional<String> getMatchupLabel(UUID matchupId) {
		return playoffMatchupRepository.findById(matchupId).filter(PlayoffMatchup::isReady).map(matchup -> new PlayoffMatchupDto(matchup.getId(), null,
				matchup.getRound().getLabel(), matchup.getTeam1().getShortName(), matchup.getTeam2().getShortName()).displayLabel());
	}

	/**
	 * Returns the matchday label for a given matchday ID.
	 */
	public Optional<String> getMatchdayLabel(UUID matchdayId) {
		return matchdayRepository.findById(matchdayId).map(Matchday::getLabel);
	}

	public ImportPreview parseAndPreview(InputStream csvStream, ImportMetadata metadata) throws IOException {
		var preview = new ImportPreview(metadata);
		var lines = readCsvLines(csvStream);

		for (int i = 0; i < lines.size(); i++) {
			var fields = lines.get(i);
			if (fields.length < (fields.length > 2 && ImportedPosition.isDns(fields[2]) ? 3 : 5)) {
				preview.addError("Row " + (i + 2) + ": Too few columns (expected: Team, PSN ID, Position, Quali, FL)");
				continue;
			}

			var teamShortName = fields[0].trim();
			var psnId = fields[1].trim();
			if (psnId.isEmpty()) {
				preview.addError("Row " + (i + 2) + ": PSN ID is empty");
				continue;
			}
			var finish = ImportedPosition.parse(fields[2]);
			var position = parseIntSafe(finish.position().trim(), "Position", i + 2, preview);
			var qualiPosition = finish.started() ? parseIntSafe(fields[3].trim(), "Quali", i + 2, preview) : Integer.valueOf(0);
			var fastestLap = finish.started() && FastestLapMarker.isSet(fields[4]);

			if (position == null || qualiPosition == null) {
				continue;
			}

			var matchResult = driverMatchingService.findDriver(psnId);
			preview.addRow(new ImportRow(teamShortName, psnId, position, qualiPosition, fastestLap, matchResult, finish.outcome()));
		}

		return preview;
	}

	/**
	 * Imports the scorecards, one per race. Races of one pairing share one match or playoff matchup.
	 *
	 * @throws ImportRejectedException when a scorecard or the target is invalid, the preview is outdated, a race is not
	 *                                 chosen or stored results would be replaced without confirmation; nothing is written
	 */
	@Transactional
	public ImportResult executeImport(List<ImportPreview> previews, ImportDecisions decisions) {
		var result = new ImportResult();
		var prepared = prepare(previews);
		requireShownState(prepared.plans(), previews, decisions.shownState());
		var plans = prepared.plans().stream().map(plan -> chooseRaces(plan, decisions.races(), prepared.season())).toList();
		requireConfirmed(plans, decisions.overwrite());
		var metadata = previews.getFirst().getMetadata();
		var season = prepared.season();
		var seasonTeams = season.getTeams();
		var raceScoring = prepared.raceScoring();
		var matchday = prepared.matchday();
		if (matchday != null && matchday.getId() == null) {
			matchday = matchdayRepository.save(matchday);
		}
		for (var plan : plans) {
			var homeTeam = plan.home();
			var awayTeam = plan.away();
			var match = plan.match();
			var earlierLineups = plan.pairingRaces().stream()
					.flatMap(race -> raceLineupRepository.findByRaceId(race.getId()).stream()).toList();
			var replacedStarts = plan.targets().stream().map(organisations::scoredTeams).toList();
			var targets = plan.options().isEmpty() ? plan.reused() : chosenRaces(plan, matchday, season);
			if (targets.isEmpty() && matchday != null) {
				if (match == null) {
					match = matchRepository.save(new Match(matchday, homeTeam, awayTeam));
				} else {
					deleteReplaced(plan.replaced(), match);
				}
			}

			// All at once, because a result that a later scorecard replaces must not bind its driver.
			targets.values().forEach(this::clearResults);

			for (int raceIndex = 0; raceIndex < previews.size(); raceIndex++) {
				var errorPrefix = previews.size() > 1 ? "Race " + (raceIndex + 1) + ": " : "";
				var raceRows = plan.rows().get(raceIndex);
				if (raceRows == null || raceRows.isEmpty()) {
					continue;
				}

				var race = targets.get(raceIndex);
				var chosenPsnIds = chosenPsnIds(earlierLineups, race);
				if (race == null && matchday == null) {
					race = playoffService.addRaceToMatchup(metadata.playoffMatchupId(), null, null, null);
					race.seatPlayoffTeams(isSecond(plan.matchup(), firstTeam(season, raceRows)) != plan.turned());
				} else if (race == null) {
					race = newRace(matchday, match, plan, raceRows, season);
				}
				race = raceRepository.save(race);

				var namedDrivers = new HashMap<UUID, String>();
				for (var row : raceRows) {
					var driver = resolveDriver(row, decisions.confirmedMatches(), decisions.createNewDrivers(), result);
					if (driver == null) {
						continue;
					}
					var earlierName = namedDrivers.putIfAbsent(driver.getId(), row.psnId());
					if (earlierName != null) {
						result.addError(errorPrefix + row.psnId()
								+ " and " + earlierName + " are the same driver: " + driver.getPsnId());
						continue;
					}

					var resolvedTeam = findTeamFlexible(row.teamShortName(), seasonTeams);
					boolean guest = resolvedTeam != null && isGuestStart(season, driver, resolvedTeam);
					if (resolvedTeam != null && !guest) {
						var start = new DriverOrganisationRule.Start(driver, replacedTeam(replacedStarts, season, driver, resolvedTeam), resolvedTeam);
						var refusal = organisations.refusals(race, List.of(start)).get(driver.getId());
						if (refusal != null) {
							result.addError(errorPrefix + refusal);
							continue;
						}
						registerSeasonDriver(season, driver, resolvedTeam);
					}

					var raceResult = new RaceResult(race, driver, row.position(), row.qualiPosition(), row.fastestLap());
					raceResult.setOutcome(row.outcome());
					scoringService.calculatePoints(raceResult, raceScoring);
					race.getResults().add(raceResult);

					if (resolvedTeam != null) {
						var existingLineup = raceLineupRepository.findByRaceIdAndDriverId(race.getId(), driver.getId());
						if (existingLineup.isEmpty()) {
							var lineup = new RaceLineup(race, driver, resolvedTeam, guest);
							if (!row.psnId().equalsIgnoreCase(driver.getPsnId())) {
								lineup.setPsnId(findAlias(driver, row.psnId()).orElse(chosenPsnIds.get(driver.getId())));
							}
							raceLineupRepository.save(lineup);
							result.incrementLineupCount();
						}
					}
				}

				raceRepository.save(race);
				scoringService.aggregateMatchScores(race);
				eventPublisher.publishEvent(new RaceResultsSavedEvent(race.getId()));
				result.addImportedRace((raceIndex + 1) + ". " + homeTeam.getShortName() + " vs " + awayTeam.getShortName());
			}
		}

		if (result.hasErrors()) {
			log.warn("Import rejected after {} validation errors; rolling back", result.getErrors().size());
			throw new ImportRejectedException(result.getErrors());
		}
		log.info("Import completed: {} races, {} new drivers",
				result.getImportedRaces().size(), result.getNewDriversCreated());
		return result;
	}

	private void clearResults(Race race) {
		raceLineupRepository.deleteAll(raceLineupRepository.findByRaceId(race.getId()));
		race.getResults().clear();
		raceRepository.saveAndFlush(race);
	}

	/** The team a replaced result of the driver counted for, if it is of the same organisation; null without one. */
	private Team replacedTeam(List<Map<UUID, Team>> replacedStarts, Season season, Driver driver, Team team) {
		return replacedStarts.stream().map(teams -> teams.get(driver.getId()))
				.filter(previous -> previous != null && organisations.sameEntrant(season, previous, team)).findFirst().orElse(null);
	}

	private void deleteReplaced(List<Race> replaced, Match match) {
		for (var race : replaced) {
			raceLineupRepository.deleteAll(raceLineupRepository.findByRaceId(race.getId()));
			match.getRaces().remove(race);
			raceRepository.delete(race);
		}
		raceRepository.flush();
	}

	private Race newRace(Matchday matchday, Match match, PairingPlan plan, List<ImportRow> rows, Season season) {
		var matchup = plan.linkedMatchup();
		var race = new Race();
		race.setMatchday(matchday);
		race.setMatch(match);
		var home = firstTeam(season, rows);
		if (plan.turned() && home != null) home = home.getId().equals(plan.home().getId()) ? plan.away() : plan.home();
		if (home != null) seat(race, match, home);
		if (matchup != null) race.setPlayoffMatchup(matchup);
		return race;
	}

	private static void seat(Race race, Match match, Team home) {
		boolean reversed = !home.getId().equals(match.getHomeTeam().getId());
		race.setHomeTeamOverride(reversed ? match.getAwayTeam() : null);
		race.setAwayTeamOverride(reversed ? match.getHomeTeam() : null);
	}

	/** The races the admin chose, by scorecard; missing ones are added up to the last chosen one. */
	private Map<Integer, Race> chosenRaces(PairingPlan plan, Matchday matchday, Season season) {
		var targets = new HashMap<>(plan.reused());
		if (plan.added().isEmpty()) return targets;
		int count = Collections.max(plan.added().values()) + 1;
		var created = plan.matchup() != null ? addToMatchup(plan, count, season) : addToMatch(plan, matchday, count);
		plan.added().forEach((scorecard, index) -> targets.put(scorecard, created.get(index)));
		return targets;
	}

	/** The first races of a matchup take the sides of their scorecards, further ones those of the matchup page. */
	private List<Race> addToMatchup(PairingPlan plan, int count, Season season) {
		var scorecards = plan.addedScorecards();
		boolean first = plan.pairingRaces().isEmpty();
		boolean secondInRace1 = isSecond(plan.matchup(), plan.home());
		var created = new ArrayList<Race>();
		for (int index = 0; index < count; index++) {
			var race = playoffService.addRaceToMatchup(plan.matchup().getId(), null, null, null);
			var rows = scorecards.get(index);
			if (first) {
				race.seatPlayoffTeams(rows == null ? secondInRace1 != (index % 2 != 0)
						: isSecond(plan.matchup(), firstTeam(season, rows)) != plan.turned());
			}
			created.add(race);
		}
		return created;
	}

	private List<Race> addToMatch(PairingPlan plan, Matchday matchday, int count) {
		var match = plan.match() != null ? plan.match() : matchRepository.save(new Match(matchday, plan.home(), plan.away()));
		var created = new ArrayList<Race>();
		for (int index = 0; index < count; index++) {
			created.add(matchService.addLeg(match.getId()).getRaces().getLast());
		}
		return created;
	}

	/**
	 * What the import would do, checked like the import itself. The checks read with locks, which MariaDB refuses in a
	 * read-only transaction.
	 *
	 * @throws ImportRejectedException when the import would be rejected
	 */
	@Transactional
	public ImportTarget inspectTarget(List<ImportPreview> previews) {
		var prepared = prepare(previews);
		var plans = prepared.plans();
		var fixed = plans.stream().filter(plan -> plan.options().isEmpty()).toList();
		var replacements = plans.stream().flatMap(plan -> Stream.concat(replacedScores(plan).stream(), plan.options().isEmpty()
				? plan.scored().stream().map(race -> resultLine(race, haveOrder(plan.pairingRaces()))) : Stream.empty())).toList();
		var choices = plans.stream().filter(plan -> !plan.options().isEmpty())
				.flatMap(plan -> raceChoices(plan, prepared.season()).stream()).sorted(Comparator.comparingInt(ImportTarget.RaceChoice::scorecard)).toList();
		return new ImportTarget(replacements, choices, fixed.stream().anyMatch(plan -> !plan.targets().isEmpty()),
				fixed.stream().flatMap(plan -> plan.targets().stream()).anyMatch(this::hasLineup), state(plans, previews));
	}

	private boolean hasLineup(Race race) {
		return !raceLineupRepository.findByRaceId(race.getId()).isEmpty();
	}

	/** Preselects a race only if its home team and, among several, a real order leave no doubt. */
	private List<ImportTarget.RaceChoice> raceChoices(PairingPlan plan, Season season) {
		var free = new ArrayList<>(plan.options().stream().filter(option -> option.blocked() == null && option.race().getResults().isEmpty()).toList());
		return plan.rows().keySet().stream().sorted().map(scorecard -> {
			var listed = firstTeam(season, plan.rows().get(scorecard));
			var selected = nextRace(plan, free, listed);
			// Tabs follow the order of the races, so the next tab can only be a later one.
			int reached = selected == null ? Integer.MAX_VALUE : selected.number();
			free.removeIf(option -> option == selected || option.isNumbered() && option.number() <= reached);
			return new ImportTarget.RaceChoice(scorecard, plan.options().stream().map(option -> new ImportTarget.RaceOption(option.value(),
					optionLabel(plan, option, listed), option.race().getResults().isEmpty() ? null : resultLine(option.race(), option.isNumbered()),
					option == selected, option.blocked() != null)).toList());
		}).toList();
	}

	private static Option nextRace(PairingPlan plan, List<Option> free, Team listed) {
		var matching = free.stream().filter(option -> sameSide(plan, homeOf(plan, option, listed), listed)).toList();
		if (matching.isEmpty()) return null;
		boolean alike = matching.stream().noneMatch(Option::isStored);
		boolean next = matching.getFirst().isNumbered() && matching.getFirst() == free.getFirst();
		return matching.size() == 1 || next || alike && !matching.getFirst().isNumbered() ? matching.getFirst() : null;
	}

	private static boolean sameSide(PairingPlan plan, Team home, Team listed) {
		var matchup = plan.linkedMatchup();
		return matchup == null ? home.getId().equals(listed.getId()) : isSecond(matchup, home) == isSecond(matchup, listed);
	}

	/** The number only appears where it stays, because undated races of a match are numbered by their ID. */
	private String optionLabel(PairingPlan plan, Option option, Team listedFirst) {
		var race = option.race();
		var parts = new ArrayList<String>();
		if (option.isNumbered()) parts.add("Race %d of %d".formatted(option.number(), plan.options().size()));
		parts.add(homeOf(plan, option, listedFirst).getShortName() + " at home");
		if (race.getTrack() != null) parts.add(race.getTrack().getName());
		if (race.getCar() != null) parts.add(race.getCar().getManufacturer() + " " + race.getCar().getName());
		if (!option.isStored()) {
			parts.add("is added");
		} else {
			boolean open = race.getResults().isEmpty();
			parts.add(open ? "no results yet" : results(race));
			if (open && hasLineup(race)) parts.add("has a saved lineup");
		}
		if (option.blocked() != null) parts.add(option.blocked());
		return String.join(" · ", parts);
	}

	/** The first races of a matchup take the sides of the scorecard unless they were set by hand. */
	private static Team homeOf(PairingPlan plan, Option option, Team listedFirst) {
		if (plan.matchup() == null || !plan.pairingRaces().isEmpty()) return option.race().getHomeTeam();
		var manual = plan.matchup().getManualTeam2Home();
		boolean second = manual == null ? isSecond(plan.matchup(), listedFirst) : manual == (option.number() % 2 != 0);
		return plan.matchup().getSlot(!second);
	}

	private Prepared prepare(List<ImportPreview> previews) {
		rejectInvalidPreviews(previews);
		var metadata = previews.getFirst().getMetadata();
        Season season;
        try {
            season = seasonRepository.findByIdForUpdate(metadata.seasonId()).orElseThrow(
                    () -> new ValidationException("Season not found in CSV import: " + metadata.seasonId()));
            raceRepository.findBySeasonForSelectionUpdate(season.getId());
        } catch (RuntimeException ex) {
            var translated = RaceSelectionConcurrency.translate(ex);
            if (translated instanceof BusinessRuleException) {
                var failure = new ImportRejectedException(List.of(translated.getMessage()));
                failure.initCause(translated);
                throw failure;
            }
            throw translated;
        }
		rejectInvalidTarget(season, metadata, previews);
		rejectInvalidScorecards(previews, season.getTeams());

		var matchday = metadata.namesOnlyMatchup() ? null : findOrPlanMatchday(season, metadata);
		var raceScoring = (matchday == null ? labelPhase(season, metadata) : matchday.getPhase()).getRaceScoring();
		if (raceScoring == null) {
			throw new ImportRejectedException(List.of("The target phase has no race scoring"));
		}
		var plans = matchday == null ? List.of(planMatchup(season, metadata, previews))
				: preflightPairings(season, matchday, metadata, byPairing(previews, season.getTeams()));
		return new Prepared(season, matchday, raceScoring, plans);
	}

	private void requireShownState(List<PairingPlan> plans, List<ImportPreview> previews, String shownState) {
		if (!hasText(shownState)) {
			throw new ImportRejectedException(List.of("Preview the import first and confirm it there"));
		}
		if (!shownState.equals(state(plans, previews))) {
			throw new ImportRejectedException(List.of("The stored results, a lineup or the scorecards differ from the preview. Preview the import again"));
		}
	}

	private void requireConfirmed(List<PairingPlan> plans, boolean overwrite) {
		var replaced = plans.stream().filter(plan -> !plan.scored().isEmpty() || !replacedScores(plan).isEmpty()).toList();
		if (!overwrite && !replaced.isEmpty()) {
			throw new ImportRejectedException(replaced.stream().map(plan -> plan.home().getShortName() + " vs " + plan.away().getShortName()
					+ " already has results. Preview the import again and confirm that they are replaced").toList());
		}
	}

	/** One line per stored score that the results of the pairing do not explain, such as a quick score. */
	private List<String> replacedScores(PairingPlan plan) {
		var lines = new ArrayList<String>();
		if (plan.match() != null) {
			var match = plan.match();
			replacedScore(plan, match.getHomeTeam(), match.getAwayTeam(), match.getHomeScore(), match.getAwayScore(),
					"quick score %s : %s").ifPresent(lines::add);
		}
		if (plan.linkedMatchup() != null) {
			var matchup = plan.linkedMatchup();
			replacedScore(plan, matchup.getTeam1(), matchup.getTeam2(), matchup.getHomeScore(), matchup.getAwayScore(),
					"score %s : %s without driver results").ifPresent(lines::add);
		}
		return lines;
	}

	private Optional<String> replacedScore(PairingPlan plan, Team home, Team away, Integer homeScore, Integer awayScore, String withoutResults) {
		if (homeScore == null && awayScore == null) return Optional.empty();
		var pairing = home.getShortName() + " vs " + away.getShortName() + ": ";
		var scored = plan.pairingRaces().stream().filter(race -> !race.getResults().isEmpty()).toList();
		if (scored.isEmpty()) return Optional.of(pairing + withoutResults.formatted(homeScore, awayScore));
		var totals = scoringService.legTotals(scored, home.getId(), scoringService.lineupsByRace(scored.stream().map(Race::getId).toList()));
		if (totals == null || Objects.equals(homeScore, totals[0]) && Objects.equals(awayScore, totals[1])) return Optional.empty();
		return Optional.of(pairing + "score %s : %s, which differs from the stored results %d : %d".formatted(homeScore, awayScore, totals[0], totals[1]));
	}

	private String resultLine(Race race, boolean numbered) {
		var number = numbered ? RaceNumbering.label(race) : null;
		return "%s vs %s%s: %s".formatted(race.getHomeTeam().getShortName(), race.awayLabel(), number == null ? "" : ", " + number, results(race));
	}

	private String results(Race race) {
		var totals = scoringService.calculateRaceTotals(race, race.getHomeTeam().getId());
		int count = race.getResults().size();
		return "%d result%s, %d : %d".formatted(count, count == 1 ? "" : "s", totals.home().official(), totals.away().official());
	}

	/** Identifies the scorecards and everything stored for their pairings, as the page showed them. */
	private String state(List<PairingPlan> plans, List<ImportPreview> previews) {
		var facts = new ArrayList<Object>();
		for (var preview : previews) {
			facts.add("scorecard");
			for (var row : preview.getRows()) {
				var driver = row.matchResult().driver();
				facts.addAll(Arrays.asList(row.teamShortName(), row.psnId(), row.position(), row.qualiPosition(), row.fastestLap(), row.outcome(),
						row.matchResult().type(), driver == null ? null : driver.getId()));
			}
		}
		for (var plan : plans) {
			facts.addAll(Arrays.asList("pairing", plan.options().size()));
			if (plan.match() != null) facts.addAll(Arrays.asList(plan.match().getId(), plan.match().getHomeScore(), plan.match().getAwayScore()));
			var matchup = plan.linkedMatchup();
			if (matchup != null) facts.addAll(Arrays.asList(matchup.getId(), matchup.getHomeScore(), matchup.getAwayScore(), matchup.getManualTeam2Home()));
			for (var race : TieBreakRule.ordered(plan.pairingRaces())) {
				facts.addAll(Arrays.asList("race", race.getId(), race.getHomeTeam() == null ? null : race.getHomeTeam().getId()));
				if (!race.getResults().isEmpty()) facts.add(results(race));
				race.getResults().stream().sorted(Comparator.comparing(row -> row.getDriver().getId())).forEach(row -> facts.addAll(Arrays.asList(
						row.getDriver().getId(), row.getPosition(), row.getQualiPosition(), row.isFastestLap(), row.getOutcome(), row.getPointsTotal())));
				raceLineupRepository.findByRaceId(race.getId()).stream().sorted(Comparator.comparing(row -> row.getDriver().getId()))
						.forEach(row -> facts.addAll(Arrays.asList("lineup", row.getDriver().getId(), row.getTeam().getId(), row.isGuest(), row.getPsnId())));
			}
		}
		var text = facts.stream().map(String::valueOf).collect(Collectors.joining("\n"));
		return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
	}

	/** The scorecards by pairing, then by race index. */
	private Map<String, Map<Integer, List<ImportRow>>> byPairing(List<ImportPreview> previews, List<Team> seasonTeams) {
		var pairings = new LinkedHashMap<String, Map<Integer, List<ImportRow>>>();
		for (int raceIndex = 0; raceIndex < previews.size(); raceIndex++) {
			for (var entry : groupByTeamPair(previews.get(raceIndex).getRows(), seasonTeams).entrySet()) {
				pairings.computeIfAbsent(entry.getKey(), key -> new HashMap<>()).put(raceIndex, entry.getValue());
			}
		}
		return pairings;
	}

	/** Plans the races of a matchup, wherever their matchdays are; new ones are added as on the matchup page. */
	private PairingPlan planMatchup(Season season, ImportMetadata metadata, List<ImportPreview> previews) {
		var rows = new HashMap<Integer, List<ImportRow>>();
		for (int raceIndex = 0; raceIndex < previews.size(); raceIndex++) {
			rows.put(raceIndex, previews.get(raceIndex).getRows());
		}
		var names = pairingTeams(rows.get(0), season.getTeams());
		var home = findTeamFlexible(names.getFirst(), season.getTeams());
		var away = findTeamFlexible(names.getLast(), season.getTeams());
		var matchup = playoffMatchupRepository.findById(metadata.playoffMatchupId()).orElseThrow();
		var previous = raceRepository.findByPlayoffMatchupId(matchup.getId());
		requireOpen(previous, metadata);
		var options = options(previous, playoffService.plannedRaces(matchup.getId()), rows.size());
		if (!options.isEmpty()) {
			rejectIncompletePool(season, previous);
			return new PairingPlan(null, matchup, matchup, home, away, rows, previous, Map.of(), List.of(), false, options, Map.of());
		}
		if (previous.isEmpty()) {
			int planned = matchup.getRound().getBestOfLegs();
			if (rows.size() > planned) {
				throw new ImportRejectedException(List.of("This round has %d race%s per matchup, but the import has %d scorecards"
						.formatted(planned, planned == 1 ? "" : "s", rows.size())));
			}
			boolean turned = contradictsHand(matchup, isSecond(matchup, home));
			return new PairingPlan(null, matchup, matchup, turned ? away : home, turned ? home : away, rows, previous, Map.of(), List.of(), turned, List.of(), Map.of());
		}
		requireNoDisqualification(previous);
		return new PairingPlan(null, matchup, matchup, home, away, rows, previous, mapRaces(season, null, metadata, previous, rows), List.of(), false, List.of(), Map.of());
	}

	/** The races to choose from when the pairing has or plans more races than scorecards. */
	private List<Option> options(List<Race> stored, List<Race> planned, int scorecards) {
		int total = stored.size() + planned.size();
		if (total < 2 || scorecards >= total) return List.of();
		var all = TieBreakRule.ordered(Stream.concat(stored.stream(), planned.stream()).toList());
		boolean ordered = haveOrder(all);
		var options = new ArrayList<Option>();
		var alike = new HashMap<UUID, Integer>();
		for (int index = 0; index < total; index++) {
			var race = all.get(index);
			int plannedIndex = planned.indexOf(race);
			if (plannedIndex >= 0 && !ordered && alike.merge(race.getHomeTeam().getId(), 1, Integer::sum) > scorecards) continue;
			options.add(new Option(plannedIndex < 0 ? race.getId().toString() : "new-" + plannedIndex, race, ordered ? index + 1 : 0, plannedIndex,
					plannedIndex < 0 && disqualificationGuard.protects(race) ? "has a DSQ history, correct it in the results editor" : null));
		}
		if (options.stream().filter(option -> option.blocked() == null).count() < scorecards) throw disqualified();
		return options;
	}

	/** Whether start times or matchdays give every race a fixed place; otherwise only the ID would. */
	private static boolean haveOrder(List<Race> races) {
		return startsDiffer(races) || matchdaysDiffer(races);
	}

	/** The races the phase plans for a regular match and that are not stored; the sides alternate as on the match page. */
	private static List<Race> plannedRaces(Match match, List<Race> stored) {
		var planned = new ArrayList<Race>();
		long reversed = stored.stream().filter(Race::hasTeamOverrides).count();
		for (int count = stored.size(); count < match.getMatchday().getPhase().getLegs(); count++) {
			var race = new Race();
			race.setMatchday(match.getMatchday());
			race.setMatch(match);
			if (count - reversed > reversed) {
				seat(race, match, match.getAwayTeam());
				reversed++;
			}
			planned.add(race);
		}
		return planned;
	}

	private PairingPlan chooseRaces(PairingPlan plan, Map<Integer, String> races, Season season) {
		if (plan.options().isEmpty()) return plan;
		var chosen = new TreeMap<Integer, Option>();
		for (var scorecard : plan.rows().keySet()) {
			chosen.put(scorecard, plan.options().stream().filter(option -> option.value().equals(races.get(scorecard))).findFirst()
					.orElseThrow(() -> new ImportRejectedException(List.of("Choose the race every scorecard belongs to"))));
		}
		if (Set.copyOf(chosen.values()).size() < chosen.size()) {
			throw new ImportRejectedException(List.of("Choose a different race for every scorecard"));
		}
		requireNoDisqualification(chosen.values().stream().filter(Option::isStored).map(Option::race).toList());
		var reused = new HashMap<Integer, Race>();
		var added = new HashMap<Integer, Integer>();
		chosen.forEach((scorecard, option) -> {
			if (option.isStored()) reused.put(scorecard, option.race());
			else added.put(scorecard, option.plannedIndex());
		});
		var home = plan.home();
		var away = plan.away();
		boolean turned = false;
		if (plan.matchup() != null && plan.pairingRaces().isEmpty()) {
			var first = chosen.firstEntry();
			boolean listedInRace1 = first.getValue().number() % 2 != 0;
			var listed = firstTeam(season, plan.rows().get(first.getKey()));
			turned = contradictsHand(plan.matchup(), isSecond(plan.matchup(), listed) == listedInRace1);
			if (listed.getId().equals(home.getId()) != (listedInRace1 != turned)) {
				home = plan.away();
				away = plan.home();
			}
		}
		return new PairingPlan(plan.match(), plan.matchup(), plan.linkedMatchup(), home, away, plan.rows(), plan.pairingRaces(), reused, List.of(), turned, plan.options(), added);
	}

    /** Completes every ownership and leg-mapping decision before any race or driver mutation. */
    private List<PairingPlan> preflightPairings(Season season, Matchday matchday, ImportMetadata metadata,
                                              Map<String, Map<Integer, List<ImportRow>>> groups) {
        var plans = new ArrayList<PairingPlan>();
        var errors = new ArrayList<String>();
        for (var group : groups.entrySet()) {
            var rows = group.getValue();
            var firstRows = rows.get(Collections.min(rows.keySet()));
            var names = firstRows.isEmpty() ? List.of(group.getKey()) : pairingTeams(firstRows, season.getTeams());
            var home = findTeamFlexible(names.getFirst(), season.getTeams());
            var away = names.size() > 1 ? findTeamFlexible(names.get(1), season.getTeams()) : null;
            if (home == null || away == null) {
                errors.add("Team not found: " + (home == null ? names.getFirst() : names.getLast()));
                continue;
            }
            var match = findPairing(matchday, home, away).orElse(null);
            var rejection = match != null || metadata.isPlayoff() ? null : matchGroups.pairingRejection(season, home, away);
            if (rejection == null && match == null) rejection = matchGroups.rejection(matchday, home, away);
            if (rejection != null) {
                errors.add(rejection);
                continue;
            }
            if (match != null && match.getWalkoverTeam() != null)
                throw new ImportRejectedException(List.of("A walkover is a team-only result. Clear the walkover before importing driver results"));
            var previous = match == null ? List.<Race>of() : raceRepository.findByMatchId(match.getId());
            if (metadata.isPlayoff()) {
                var playoffLegs = raceRepository.findByPlayoffMatchupId(metadata.playoffMatchupId());
                if (playoffLegs.stream().anyMatch(this::protectsHistory)) {
                    previous = playoffLegs;
                } else {
                    var targetIds = previous.stream().map(Race::getId).collect(Collectors.toSet());
                    var elsewhere = playoffLegs.stream().filter(leg -> !targetIds.contains(leg.getId())).toList();
                    if (!elsewhere.isEmpty()) {
                        errors.add("The playoff matchup already has " + elsewhere.size() + " race(s) on "
                                + elsewhere.stream().map(leg -> leg.getMatchday().getLabel()).distinct().sorted().collect(Collectors.joining(", "))
                                + ". Enter their results in the race editor or delete those races before importing.");
                        continue;
                    }
                }
            }
            requireOpen(previous, metadata);
            var matchup = metadata.isPlayoff() ? playoffMatchupRepository.findById(metadata.playoffMatchupId()).orElseThrow() : null;
            var options = options(previous, matchup != null ? List.of()
                    : plannedRaces(match == null ? new Match(matchday, home, away) : match, previous), rows.size());
            if (!options.isEmpty()) {
                rejectIncompletePool(season, previous);
                plans.add(new PairingPlan(match, null, matchup, home, away, rows, previous, Map.of(), List.of(), false, options, Map.of()));
                continue;
            }
            requireNoDisqualification(previous);
            var reused = mapRaces(season, matchday, metadata, previous, rows);
            boolean turned = previous.isEmpty() && matchup != null && contradictsHand(matchup, isSecond(matchup, home));
            plans.add(new PairingPlan(match, null, matchup, turned ? away : home, turned ? home : away, rows, previous, reused,
                    reused.isEmpty() ? previous : List.of(), turned, List.of(), Map.of()));
        }
        rejectIfAny(errors);
        return plans;
    }

    /** The first races of a matchup take the sides set by hand, not those of their scorecards. */
    private static boolean contradictsHand(PlayoffMatchup matchup, boolean secondInRace1) {
        return matchup.getManualTeam2Home() != null && matchup.getManualTeam2Home() != secondInRace1;
    }

    /** Whether the team plays for the second slot; stored races may still name another team of the organisation. */
    private static boolean isSecond(PlayoffMatchup matchup, Team team) {
        var slot = matchup.slotOf(team);
        return slot == null ? matchup.isFromSecondSlot(team) : slot.getId().equals(matchup.getTeam2().getId());
    }

    private boolean protectsHistory(Race race) { return incidentGuard.keepsRow(race) || penaltyGuard.protects(race) || disqualificationGuard.protects(race); }

    private void requireOpen(List<Race> previous, ImportMetadata metadata) {
        if (previous.stream().anyMatch(WalkoverScoring::isWalkover))
            throw new ImportRejectedException(List.of("A walkover is a team-only result. Clear the walkover before importing driver results"));
        if (previous.stream().anyMatch(race -> protectsHistory(race) && !Objects.equals(
                race.getPlayoffMatchup() == null ? null : race.getPlayoffMatchup().getId(), metadata.playoffMatchupId()))) {
            throw new ImportRejectedException(List.of("Preserve the race history's original regular/playoff identity"));
        }
        if (previous.stream().anyMatch(race -> race.getPlayoffMatchup() != null && race.getPlayoffMatchup().isComplete())) {
            throw new ImportRejectedException(List.of(PlayoffDecisionGuard.DECIDED));
        }
        if (previous.stream().anyMatch(race -> race.getPlayoffMatchup() != null
                && !race.getPlayoffMatchup().getId().equals(metadata.playoffMatchupId()))) {
            throw new ImportRejectedException(List.of("The pairing's races belong to another playoff matchup"));
        }
    }

    private void requireNoDisqualification(List<Race> races) {
        if (races.stream().anyMatch(disqualificationGuard::protects)) throw disqualified();
    }

    private static ImportRejectedException disqualified() {
        return new ImportRejectedException(List.of("Results-only imports cannot replace permanent DSQ history; correct driver results in the native editor"));
    }

    /**
     * The stored race of every scorecard, on any matchday if {@code matchday} is null. A stored race keeps its sides and
     * its setup, whichever team its scorecard lists first. Empty when there is no race yet, or when the import can replace
     * races without setup by as many with the same home teams; everything else that is not certain is rejected.
     */
    private Map<Integer, Race> mapRaces(Season season, Matchday matchday, ImportMetadata metadata, List<Race> previous,
                                        Map<Integer, List<ImportRow>> incoming) {
        if (previous.isEmpty()) return Map.of();
        boolean configured = rejectIncompletePool(season, previous);
        boolean kept = configured || previous.stream().anyMatch(race -> pickGuard.protects(race) || protectsHistory(race));
        boolean sameTarget = previous.size() == incoming.size() && previous.stream().allMatch(race -> race.getHomeTeam() != null
                && (matchday == null || race.getMatchday() != null && race.getMatchday().getId().equals(matchday.getId()))
                && (kept || Objects.equals(race.getPlayoffMatchup() == null ? null : race.getPlayoffMatchup().getId(), metadata.playoffMatchupId())));
        if (sameTarget && previous.size() == 1) return Map.of(incoming.keySet().iterator().next(), previous.getFirst());

        var indexes = incoming.keySet().stream().sorted().toList();
        var listed = indexes.stream().map(index -> side(matchday, previous, firstTeam(season, incoming.get(index)))).toList();
        if (sameTarget && hasRaceOrder(previous)) {
            var ordered = inRaceOrder(previous);
            var homes = ordered.stream().map(race -> side(matchday, previous, race.getHomeTeam())).toList();
            if (homes.equals(listed)) {
                var mapped = new HashMap<Integer, Race>();
                for (int i = 0; i < ordered.size(); i++) mapped.put(indexes.get(i), ordered.get(i));
                return mapped;
            }
            if (ordered.stream().map(race -> side(matchday, previous, race.getAwayTeam())).toList().equals(listed)) {
                throw new ImportRejectedException(List.of(
                        "%s: %s is at home in the first race, but the first scorecard has %s at home. If the sides were swapped by hand, swap them back, import and swap again. Otherwise upload the scorecards in race order."
                                .formatted(pairing(previous), ordered.getFirst().getHomeTeam().getShortName(), ordered.getFirst().getAwayTeam().getShortName())));
            }
        }
        if (kept) throw ambiguousOverwrite();
        if (matchday == null || previous.stream().anyMatch(CsvImportService::hasSetup) || !sameHomes(previous, listed)) {
            throw new ImportRejectedException(List.of(
                    "The scorecards of %s do not fit its stored races (%d) for certain, and replacing them could change their setup, number or home teams. %s, or enter the results in the race editor."
                            .formatted(pairing(previous), previous.size(), previous.getFirst().getPlayoffMatchup() != null
                                    ? "Import one scorecard per stored race, in race order and with the home team first, after adding a missing race on the matchup page"
                                    : "Import one scorecard per stored race, in race order and with the home team first, after adding a missing race on the matchday page")));
        }
        return Map.of();
    }

    /** Returns whether any race has a selection from the season pool. */
    private static boolean rejectIncompletePool(Season season, List<Race> previous) {
        boolean configured = previous.stream().anyMatch(race -> race.getCarPoolEntry() != null
                || season.getCarPoolMode() == CarPoolMode.CATEGORY_POOL && race.getCar() != null);
        if (configured && (season.getCarPoolMode() != CarPoolMode.CATEGORY_POOL || previous.stream()
                .anyMatch(race -> (race.getCar() == null) != (race.getCarPoolEntry() == null)))) {
            throw new ImportRejectedException(List.of("Cannot overwrite an incomplete category pool selection. Configure or clear it in race setup first."));
        }
        return configured;
    }

    private Team firstTeam(Season season, List<ImportRow> rows) {
        return rows.isEmpty() ? null : findTeamFlexible(rows.getFirst().teamShortName(), season.getTeams());
    }

    /** Without a matchday the races are those of a matchup, where a scorecard may name a sub-team of its slot. */
    private static UUID side(Matchday matchday, List<Race> races, Team team) {
        if (team == null) return null;
        var matchup = matchday == null ? races.getFirst().getPlayoffMatchup() : null;
        return matchup == null ? team.getId() : matchup.getSlot(!isSecond(matchup, team)).getId();
    }

    private static boolean sameHomes(List<Race> races, List<UUID> listed) {
        var left = new ArrayList<>(listed);
        return races.size() == listed.size()
                && races.stream().allMatch(race -> race.getHomeTeam() != null && left.remove(race.getHomeTeam().getId()));
    }

    /** Start times or matchdays order the races, else one race per home team of a match shows which is race 1. */
    private static boolean hasRaceOrder(List<Race> races) {
        return startsDiffer(races) || matchdaysDiffer(races) || races.stream().allMatch(race -> race.getMatch() != null)
                && races.stream().map(race -> race.getHomeTeam().getId()).distinct().count() == races.size();
    }

    /** Without such an order the race with the sides of its match is race 1, because the match is created from it. */
    private static List<Race> inRaceOrder(List<Race> races) {
        return startsDiffer(races) || matchdaysDiffer(races) ? TieBreakRule.ordered(races) : races.stream().sorted(Comparator.comparing(Race::hasTeamOverrides)).toList();
    }

    private static boolean startsDiffer(List<Race> races) {
        return races.stream().map(Race::getDateTime).filter(Objects::nonNull).distinct().count() == races.size();
    }

    private static boolean matchdaysDiffer(List<Race> races) {
        return races.stream().map(race -> race.getMatchday().getSortIndex()).distinct().count() == races.size();
    }

    private static boolean hasSetup(Race race) {
        return race.getTrack() != null || race.getCar() != null || race.getSettings() != null || race.getDateTime() != null
                || race.getCalendarEventId() != null || !race.getAttachments().isEmpty();
    }

    private static String pairing(List<Race> races) {
        var first = races.getFirst();
        return first.getHomeTeam() == null || first.getAwayTeam() == null ? "this match"
                : first.getHomeTeam().getShortName() + " vs " + first.getAwayTeam().getShortName();
    }

    private static ImportRejectedException ambiguousOverwrite() {
        return new ImportRejectedException(List.of("The overwrite is ambiguous: the scorecards do not fit the stored races for certain, and these hold protected selections, private picks, penalty corrections or incident cases. Enter the results in the race editor."));
    }

    /**
     * {@code matchup} is set when only a matchup is named, {@code linkedMatchup} for every playoff import. {@code options}
     * is empty unless the admin has to choose the races; then {@code reused} and {@code added} hold the choice.
     */
    private record PairingPlan(Match match, PlayoffMatchup matchup, PlayoffMatchup linkedMatchup, Team home, Team away,
                               Map<Integer, List<ImportRow>> rows, List<Race> pairingRaces, Map<Integer, Race> reused,
                               List<Race> replaced, boolean turned, List<Option> options, Map<Integer, Integer> added) {
        List<Race> targets() { return reused.isEmpty() ? replaced : List.copyOf(reused.values()); }

        List<Race> scored() { return TieBreakRule.ordered(targets()).stream().filter(race -> !race.getResults().isEmpty()).toList(); }

        /** The rows of the scorecards that go into added races, by the order in which those are added. */
        Map<Integer, List<ImportRow>> addedScorecards() {
            return added.entrySet().stream().collect(Collectors.toMap(Map.Entry::getValue, entry -> rows.get(entry.getKey())));
        }
    }

    /**
     * A race of the pairing. {@code number} is 0 without a fixed order, {@code plannedIndex} is the place among the races
     * that are not stored and -1 for a stored one.
     */
    private record Option(String value, Race race, int number, int plannedIndex, String blocked) {
        boolean isStored() { return plannedIndex < 0; }

        boolean isNumbered() { return number > 0; }
    }

    /** {@code matchday} is null when only a matchup is named and has no ID while it is not stored. */
    private record Prepared(Season season, Matchday matchday, RaceScoring raceScoring, List<PairingPlan> plans) {}

	private static void rejectInvalidPreviews(List<ImportPreview> previews) {
		if (previews.isEmpty()) {
			throw new ImportRejectedException(List.of("No previews provided for import"));
		}
		var errors = new ArrayList<String>();
		var metadata = previews.get(0).getMetadata();
		for (int i = 0; i < previews.size(); i++) {
			var preview = previews.get(i);
			var prefix = previews.size() > 1 ? "Race " + (i + 1) + ": " : "";
			preview.getErrors().forEach(error -> errors.add(prefix + error));
			if (!Objects.equals(preview.getMetadata(), metadata)) {
				errors.add(prefix + "import metadata differs from race 1");
			}
		}
		if (!errors.isEmpty()) {
			throw new ImportRejectedException(errors);
		}
	}

	/** Rejects scorecards that are no pairing of two season teams or whose rows the result editor would refuse. */
	private void rejectInvalidScorecards(List<ImportPreview> previews, List<Team> seasonTeams) {
		var errors = new ArrayList<String>();
		for (int i = 0; i < previews.size(); i++) {
			var prefix = previews.size() > 1 ? "Race " + (i + 1) + ": " : "";
			var rows = previews.get(i).getRows();
			var names = List.copyOf(blockOrder(rows, seasonTeams).values());
			if (names.size() != 2) {
				errors.add(prefix + "A scorecard needs exactly two teams, found " + names.size() + ": " + String.join(", ", names));
			}
			names.stream().filter(name -> findTeamFlexible(name, seasonTeams) == null)
					.forEach(name -> errors.add(prefix + "Team not found: " + name));
			if (names.size() == 2) {
				parentConflict(findTeamFlexible(names.getFirst(), seasonTeams), findTeamFlexible(names.getLast(), seasonTeams))
						.ifPresent(conflict -> errors.add(prefix + conflict));
			}
			var psnIds = new HashSet<String>();
			var positions = new HashSet<Integer>();
			var qualiPositions = new HashSet<Integer>();
			for (var row : rows) {
				if (!psnIds.add(row.psnId().toLowerCase(Locale.ROOT))) {
					errors.add(prefix + "Driver appears twice: " + row.psnId());
				}
				if (!row.outcome().isPlaced()) continue;
				if (row.position() < 1 || row.position() > 12 || row.qualiPosition() < 1 || row.qualiPosition() > 12) {
					errors.add(prefix + "Positions must be between 1 and 12: " + row.psnId());
				} else {
					if (!positions.add(row.position())) {
						errors.add(prefix + "Finishing position " + row.position() + " appears twice");
					}
					if (!qualiPositions.add(row.qualiPosition())) {
						errors.add(prefix + "Qualifying position " + row.qualiPosition() + " appears twice");
					}
				}
			}
			if (rows.stream().filter(ImportRow::fastestLap).count() > 1) {
				errors.add(prefix + "More than one driver has the fastest lap");
			}
		}
		rejectIfAny(errors);
	}

	/** The scoring counts the drivers of a sub-team for its parent as well, so the parent would get all points. */
	private static Optional<String> parentConflict(Team first, Team second) {
		if (first == null || second == null) return Optional.empty();
		return Optional.ofNullable(MainTeamRule.mainOf(first, second)).map(main -> "%s is the parent team of %s and would get the points of both. Their match cannot be imported"
				.formatted(main.getShortName(), (main.equals(first) ? second : first).getShortName()));
	}

	/** Rejects metadata that points outside the season or at a playoff matchup the scorecards do not belong to. */
	private void rejectInvalidTarget(Season season, ImportMetadata metadata, List<ImportPreview> previews) {
		var errors = new ArrayList<String>();
		var matchday = metadata.hasMatchdayId() ? matchdayRepository.findById(metadata.matchdayId()).orElse(null) : null;
		if (matchday != null && !matchday.getSeason().getId().equals(season.getId())) {
			errors.add("The matchday does not belong to the selected season");
		}
		if (!metadata.isPlayoff()) {
			if (!metadata.namesMatchday()) {
				errors.add("Select a matchday for the import");
			}
			if (matchday != null && matchday.getPhase().isBracket()) {
				errors.add("A playoff matchday needs a playoff matchup");
			}
			rejectIfAny(errors);
			return;
		}
		var matchup = playoffMatchupRepository.findById(metadata.playoffMatchupId()).orElse(null);
		if (matchup == null) {
			errors.add("The playoff matchup does not exist");
			rejectIfAny(errors);
			return;
		}
		if (matchup.isSettled()) {
			errors.add(PlayoffDecisionGuard.DECIDED);
		}
		var playoffPhase = matchup.getRound().getPlayoff().getPhase();
		if (!playoffPhase.getSeason().getId().equals(season.getId())) {
			errors.add("The playoff matchup does not belong to the selected season");
		} else {
			errors.addAll(foreignPairings(matchup, previews, season.getTeams()));
			parentConflict(matchup.getTeam1(), matchup.getTeam2()).ifPresent(errors::add);
		}
		if (matchday != null && !matchday.getPhase().getId().equals(playoffPhase.getId())) {
			errors.add("The matchday does not belong to the playoff matchup's phase");
		}
		rejectIfAny(errors);
	}

	/** Points count only for the team in the slot and its sub-teams, so no other team of the organisation may be named. */
	private List<String> foreignPairings(PlayoffMatchup matchup, List<ImportPreview> previews, List<Team> seasonTeams) {
		var errors = new LinkedHashSet<String>();
		for (var preview : previews) {
			var names = List.copyOf(blockOrder(preview.getRows(), seasonTeams).values());
			var slots = names.stream().map(name -> findTeamFlexible(name, seasonTeams)).filter(Objects::nonNull)
					.map(matchup::slotOf).filter(Objects::nonNull).map(Team::getId).collect(Collectors.toSet());
			if (names.size() != 2 || slots.size() != 2) {
				errors.add("The scorecard teams " + String.join(" and ", names) + " are not the teams of the playoff matchup"
						+ (matchup.isReady() ? ". Expected " + matchup.getTeam1().getShortName() + " and " + matchup.getTeam2().getShortName()
						+ " or a sub-team of them" : ""));
			}
		}
		return List.copyOf(errors);
	}

	private static void rejectIfAny(List<String> errors) {
		if (!errors.isEmpty()) {
			throw new ImportRejectedException(errors);
		}
	}

	private static Map<UUID, String> chosenPsnIds(List<RaceLineup> matchRows, Race leg) {
		var chosen = new HashMap<UUID, String>();
		matchRows.stream().filter(row -> row.getPsnId() != null)
				.forEach(row -> chosen.putIfAbsent(row.getDriver().getId(), row.getPsnId()));
		matchRows.stream().filter(row -> leg != null && row.getRace().getId().equals(leg.getId()))
				.forEach(row -> chosen.put(row.getDriver().getId(), row.getPsnId()));
		return chosen;
	}

	/** The driver may be detached, so his aliases are read from the database. */
	private Optional<String> findAlias(Driver driver, String name) {
		return psnAliasRepository.findByAliasIgnoreCase(name)
				.filter(alias -> alias.getDriver().getId().equals(driver.getId())).map(PsnAlias::getAlias);
	}

	private Driver resolveDriver(ImportRow row, Map<String, UUID> confirmedMatches,
	                             Set<String> createNewDrivers, ImportResult result) {
		var matchResult = row.matchResult();

		if (matchResult.type() == DriverMatchingService.MatchType.EXACT) {
			return matchResult.driver();
		}

		if (matchResult.type() == DriverMatchingService.MatchType.FUZZY) {
			var confirmedId = confirmedMatches.get(row.psnId());
			if (confirmedId != null) {
				var confirmed = driverRepository.findById(confirmedId);
				if (confirmed.isEmpty()) {
					result.addError("Confirmed driver no longer exists for: " + row.psnId());
				}
				return confirmed.orElse(null);
			}
		}

		if (createNewDrivers.contains(row.psnId()) || matchResult.type() == DriverMatchingService.MatchType.NONE) {
			// Check if driver already exists to avoid constraint violation
			var existingDriver = driverRepository.findByPsnId(row.psnId());
			if (existingDriver.isPresent()) {
				return existingDriver.get();
			}

			var newDriver = new Driver(row.psnId(), row.psnId());
			driverRepository.save(newDriver);
			result.incrementNewDrivers();
			log.info("Created new driver: {}", sanitize(row.psnId()));
			return newDriver;
		}

		result.addError("Driver could not be assigned: " + row.psnId());
		return null;
	}

	/** Whether the driver is rostered for another organisation. */
	private boolean isGuestStart(Season season, Driver driver, Team team) {
		return seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver.getId())
				.filter(roster -> !roster.getTeam().getParentOrSelf().getId().equals(team.getParentOrSelf().getId())).isPresent();
	}

	/** Rosters a driver on first appearance and never moves an existing roster entry. */
	private void registerSeasonDriver(Season season, Driver driver, Team team) {
		if (seasonDriverRepository.findBySeasonIdAndDriverId(season.getId(), driver.getId()).isPresent()) return;
		seasonDriverRepository.save(new SeasonDriver(season, driver, team));
		log.debug("Created SeasonDriver: {} -> {} ({})", sanitize(driver.getPsnId()), sanitize(team.getShortName()), sanitize(season.getName()));
	}

	/**
	 * Finds a team by short name within the season's assigned teams.
	 * Flexible matching: exact → case-insensitive → normalized (spaces ↔ underscores).
	 */
	private Team findTeamFlexible(String shortName, List<Team> seasonTeams) {
		// 1. Exact match within season teams
		for (var team : seasonTeams) {
			if (team.getShortName().equals(shortName)) {
				return team;
			}
		}
		// 2. Case-insensitive
		for (var team : seasonTeams) {
			if (team.getShortName().equalsIgnoreCase(shortName)) {
				return team;
			}
		}
		// 3. Normalized (spaces ↔ underscores)
		var withUnderscores = shortName.replace(" ", "_");
		var withSpaces = shortName.replace("_", " ");
		for (var team : seasonTeams) {
			var sn = team.getShortName();
			if (sn.equalsIgnoreCase(withUnderscores) || sn.equalsIgnoreCase(withSpaces)) {
				return team;
			}
		}
		return null;
	}

	/** The phase a label-addressed matchday lives in: the playoff phase for a playoff import, otherwise REGULAR. */
	private SeasonPhase labelPhase(Season season, ImportMetadata metadata) {
		if (metadata.isPlayoff()) {
			return playoffMatchupRepository.findById(metadata.playoffMatchupId())
					.orElseThrow(() -> new ValidationException(
							"Playoff matchup not found in CSV import: " + metadata.playoffMatchupId()))
					.getRound().getPlayoff().getPhase();
		}
		return seasonPhaseService.findRegularPhase(season.getId());
	}

	private Matchday findOrPlanMatchday(Season season, ImportMetadata metadata) {
		if (metadata.hasMatchdayId()) {
			return matchdayRepository.findById(metadata.matchdayId())
					.orElseThrow(() -> new ValidationException(
							"Matchday not found in CSV import: " + metadata.matchdayId()));
		}
		// Label lookup and sortIndex stay inside one phase, so a same-named matchday of another
		// phase is never reused and PLAYOFF indexes (>= 100) never shift the REGULAR ones.
		var phase = labelPhase(season, metadata);
		var phaseMatchdays = matchdayRepository.findByPhaseIdOrderBySortIndexAsc(phase.getId());
		if (seasonPhaseService.keepsMatchdaysPerGroup(phase)) {
			throw new ValidationException("This Swiss phase has groups. Select an existing round of the group for the import");
		}
		return phaseMatchdays.stream()
				.filter(md -> md.getLabel().strip().equalsIgnoreCase(metadata.matchdayLabel().strip()))
				.findFirst()
				.orElseGet(() -> {
					var maxIndex = phaseMatchdays.stream()
							.mapToInt(Matchday::getSortIndex)
							.max().orElse(phase.isBracket() ? 99 : 0);
					return new Matchday(phase, metadata.matchdayLabel(), maxIndex + 1);
				});
	}

	/** Keys a scorecard by its two teams regardless of block order, so A/B and B/A are one pairing. */
	private Map<String, List<ImportRow>> groupByTeamPair(List<ImportRow> rows, List<Team> seasonTeams) {
		var blocks = blockOrder(rows, seasonTeams);
		if (blocks.size() == 2) {
			return Map.of(blocks.keySet().stream().sorted().collect(Collectors.joining("|")), rows);
		}
		// Fallback: group all under first team
		return Map.of(blocks.isEmpty() ? "UNKNOWN" : blocks.firstEntry().getKey(), rows);
	}

	/** The pairing's two teams in block order. */
	private List<String> pairingTeams(List<ImportRow> rows, List<Team> seasonTeams) {
		return List.copyOf(blockOrder(rows, seasonTeams).values());
	}

	/**
	 * Team names in the order their blocks appear, keyed by the resolved team so spelling variants of
	 * one team collapse while different teams with similar short names stay apart.
	 */
	private LinkedHashMap<String, String> blockOrder(List<ImportRow> rows, List<Team> seasonTeams) {
		var byTeam = new LinkedHashMap<String, String>();
		rows.forEach(row -> byTeam.putIfAbsent(teamKey(row.teamShortName(), seasonTeams), row.teamShortName()));
		return byTeam;
	}

	private String teamKey(String teamShortName, List<Team> seasonTeams) {
		var team = findTeamFlexible(teamShortName, seasonTeams);
		return team != null ? team.getId().toString() : teamShortName.replace('_', ' ').toLowerCase(Locale.ROOT);
	}

	private Optional<Match> findPairing(Matchday matchday, Team home, Team away) {
		return matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(matchday.getId(), home.getId(), away.getId())
				.or(() -> matchRepository.findFirstByMatchdayIdAndHomeTeamIdAndAwayTeamId(
						matchday.getId(), away.getId(), home.getId()));
	}

	private List<String[]> readCsvLines(InputStream stream) throws IOException {
		var lines = new ArrayList<String[]>();
		try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
			String line;
			boolean firstLine = true;
			while ((line = reader.readLine()) != null) {
				if (firstLine) {
					firstLine = false;
					if (line.toLowerCase().contains("team") || line.toLowerCase().contains("psn")) {
						continue; // Skip header
					}
				}
				if (!hasText(line)) {
					continue;
				}
				lines.add(line.split("[,;\\t]", -1));
			}
		}
		return lines;
	}

	private Integer parseIntSafe(String value, String fieldName, int lineNumber, ImportPreview preview) {
		try {
			return Integer.parseInt(value);
		} catch (NumberFormatException e) {
			preview.addError("Row " + lineNumber + ": Invalid value for " + fieldName + ": " + value);
			return null;
		}
	}

	/**
	 * What the admin decided on the preview.
	 *
	 * @param confirmedMatches  the driver per similar PSN ID
	 * @param createNewDrivers  the PSN IDs of new drivers
	 * @param races             the {@link ImportTarget.RaceOption#value()} per scorecard that has a choice
	 * @param overwrite         whether stored results may be replaced
	 * @param shownState        the {@link ImportTarget#state()} of the preview
	 */
	public record ImportDecisions(Map<String, UUID> confirmedMatches, Set<String> createNewDrivers, Map<Integer, String> races,
	                              boolean overwrite, String shownState) {
	}

	public record PlayoffMatchupDto(UUID id, String seasonDisplayLabel, String roundLabel,
	                                String team1, String team2) {
		public String displayLabel() {
			return roundLabel + ": " + team1 + " vs " + team2;
		}
	}

	public record ImportMetadata(UUID seasonId, String matchdayLabel, String track, String car,
	                             UUID playoffMatchupId, UUID matchdayId) {
		public ImportMetadata(UUID seasonId, String matchdayLabel, String track, String car) {
			this(seasonId, matchdayLabel, track, car, null, null);
		}

		public ImportMetadata(UUID seasonId, String matchdayLabel, String track, String car,
		                      UUID playoffMatchupId) {
			this(seasonId, matchdayLabel, track, car, playoffMatchupId, null);
		}

		public boolean isPlayoff() {
			return playoffMatchupId != null;
		}

		public boolean hasMatchdayId() {
			return matchdayId != null;
		}

		public boolean namesMatchday() {
			return hasMatchdayId() || hasText(matchdayLabel);
		}

		/** The import page names no matchday for a playoff import, because every race of a matchup has its own. */
		public boolean namesOnlyMatchup() {
			return isPlayoff() && !namesMatchday();
		}
	}

	public record ImportRow(String teamShortName, String psnId, int position, int qualiPosition,
	                        boolean fastestLap, DriverMatchingService.MatchResult matchResult, RaceOutcome outcome) {

		public ImportRow(String teamShortName, String psnId, int position, int qualiPosition, boolean fastestLap,
		                 DriverMatchingService.MatchResult matchResult) {
			this(teamShortName, psnId, position, qualiPosition, fastestLap, matchResult, RaceOutcome.FINISHED);
		}

		public String getPositionLabel() {
			return switch (outcome) {
				case FINISHED -> Integer.toString(position);
				case DNS -> outcome.name();
				default -> position + " " + outcome;
			};
		}

		public String getQualiLabel() { return outcome.isPlaced() ? Integer.toString(qualiPosition) : "–"; }
	}

	@Getter
	public static class ImportPreview {
		private final ImportMetadata metadata;
		private final List<ImportRow> rows = new ArrayList<>();
		private final List<String> errors = new ArrayList<>();

		public ImportPreview(ImportMetadata metadata) {
			this.metadata = metadata;
		}

		public void addRow(ImportRow row) {
			rows.add(row);
		}

		public void addError(String error) {
			errors.add(error);
		}

		public boolean hasErrors() {
			return !errors.isEmpty();
		}

		public boolean hasFuzzyMatches() {
			return rows.stream().anyMatch(r -> r.matchResult().needsConfirmation());
		}

		public boolean hasNewDrivers() {
			return rows.stream().anyMatch(r -> !r.matchResult().isMatch());
		}
	}

	@Getter
	public static class ImportResult {
		private final List<String> importedRaces = new ArrayList<>();
		private final List<String> errors = new ArrayList<>();
		private int newDriversCreated;
		private int lineupCount;

		public void addImportedRace(String race) {
			importedRaces.add(race);
		}

		public void addError(String error) {
			errors.add(error);
		}

		public void incrementNewDrivers() {
			newDriversCreated++;
		}

		public void incrementLineupCount() {
			lineupCount++;
		}

		public void setNewDriversCreated(int count) {
			newDriversCreated = count;
		}

		public void setLineupCount(int count) {
			lineupCount = count;
		}

		public boolean hasErrors() {
			return !errors.isEmpty();
		}
	}
}
