package org.ctc.admin.service;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PickState;
import org.ctc.domain.model.PickTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffCarSelectionService;
import org.ctc.domain.service.PlayoffHomeSides;
import org.ctc.domain.service.RaceCarSelectionService;
import org.ctc.domain.service.RaceTrackSelectionService;
import org.ctc.domain.service.ScoreWriteLockService;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveEntryService.StoredLive;
import org.ctc.live.LiveTelemetryMemory;
import org.ctc.live.LiveTelemetryMemory.Telemetry;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Swaps home and away of a pairing by hand; drivers, results, penalties and decisions stay with their teams. */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeSideSwapService {

	/** A race counts as live this long after its last live position. */
	private static final Duration LIVE = Duration.ofHours(1);

	/** The team that is at home now, in race 1 when the pairing has several races. */
	public record Swapped(String homeTeam, boolean severalRaces) {
		public String message() {
			return "%s is at home%s now. Graphics, Discord posts and calendar events keep the old order until you create them again"
					.formatted(homeTeam, severalRaces ? " in race 1" : "");
		}
	}

	private final MatchRepository matches;
	private final PlayoffMatchupRepository matchups;
	private final PlayoffSeedRepository seeds;
	private final RaceRepository races;
	private final MatchdayPickRepository picks;
	private final PickPublicationAttemptRepository publications;
	private final ScoreWriteLockService scoreLocks;
	private final PlayoffCarSelectionService playoffSelections;
	private final RaceCarSelectionService carSelections;
	private final RaceTrackSelectionService trackSelections;
	private final LiveEntryService liveEntries;
	private final LiveTelemetryMemory telemetry;
	private final Clock clock;

	/**
	 * Swaps the sides of the match and all its races; a match that belongs to a playoff matchup is swapped with it.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Swapped swapMatch(UUID matchId) {
		scoreLocks.lockMatch(matchId);
		var match = matches.findById(matchId).orElseThrow(() -> new EntityNotFoundException("Match", matchId));
		if (!match.hasTwoTeams()) {
			throw new BusinessRuleException("Home and away can only be swapped between two teams");
		}
		var legs = races.findByMatchId(matchId);
		var matchup = legs.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst();
		if (matchup.isPresent()) {
			return swapMatchup(matchup.get().getId());
		}
		requireSwappable(match.getMatchday().getSeason(), legs);
		turn(match, legs);
		log.info("Swapped home and away of match {}", matchId);
		return new Swapped(match.homeTeamOfFirstRace().getShortName(), legs.size() > 1);
	}

	/** Swaps the sides of all races of the matchup and of those still to be added; its bracket slots stay. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Swapped swapMatchup(UUID matchupId) {
		var matchup = matchups.findById(matchupId).orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
		var playoff = matchup.getRound().getPlayoff();
		playoffSelections.lock(playoff);
		if (!matchup.isReady() || matchup.isBye()) {
			throw new BusinessRuleException("Home and away can only be swapped between two teams");
		}
		var legs = races.findByPlayoffMatchupId(matchupId);
		requireSwappable(playoff.getSeason(), legs);
		var seedNumbers = PlayoffHomeSides.seedNumbers(seeds.findByPlayoffId(playoff.getId()));
		boolean team2First = !PlayoffHomeSides.startsWithTeam2(matchup, legs, seedNumbers);
		boolean sideOfTheSeeds = team2First == PlayoffHomeSides.team2IsBetterSeeded(matchup.getTeam1(), matchup.getTeam2(), seedNumbers);
		// Swapping back ends the decision by hand, so the matchup follows the seeds again.
		matchup.setManualTeam2Home(matchup.getManualTeam2Home() != null && sideOfTheSeeds ? null : team2First);
		legs.stream().map(Race::getMatch).filter(Objects::nonNull).distinct()
				.forEach(match -> turn(match, legs.stream().filter(race -> match.equals(race.getMatch())).toList()));
		legs.stream().filter(race -> race.getMatch() == null).forEach(race -> race.seatPlayoffTeams(!race.hasTeamOverrides()));
		matchups.save(matchup);
		log.info("Swapped home and away of playoff matchup {}", matchupId);
		return new Swapped((team2First ? matchup.getTeam2() : matchup.getTeam1()).getShortName(), RaceNumbering.isNumbered(matchup));
	}

	private static void turn(Match match, List<Race> legs) {
		for (var race : legs.stream().filter(Race::hasTeamOverrides).toList()) {
			var home = race.getHomeTeam();
			race.setHomeTeamOverride(race.getAwayTeam());
			race.setAwayTeamOverride(home);
		}
		var home = match.getHomeTeam();
		var homeScore = match.getHomeScore();
		match.setHomeTeam(match.getAwayTeam());
		match.setAwayTeam(home);
		match.setHomeScore(match.getAwayScore());
		match.setAwayScore(homeScore);
	}

	private void requireSwappable(Season season, List<Race> legs) {
		for (var race : legs) {
			Stream.of(openPick(race), openPublication(race), runningLive(race)).flatMap(Optional::stream).findFirst().ifPresent(reason -> {
				throw new BusinessRuleException(reason);
			});
		}
		var cars = legs.stream().map(race -> new RaceCarSelectionService.Assignment(race.getId(), race.getAwayTeam().getId(), false,
				race.getCarPoolEntry() == null ? null : race.getCarPoolEntry().getId(), race.getCar() == null ? null : race.getCar().getId())).toList();
		var selection = carSelections.validateAssignments(season.getId(), cars);
		if (!selection.valid()) {
			throw new BusinessRuleException(selection.message());
		}
		var rejection = trackSelections.rejection(season, legs.stream()
				.map(race -> new RaceTrackSelectionService.Assignment(race.getId(), race.getAwayTeam(), race.getTrack())).toList());
		if (rejection != null) {
			throw new BusinessRuleException(rejection);
		}
	}

	/** An approved pick stays with the team that made it, but while picks are open that team can still change it. */
	private Optional<String> openPick(Race race) {
		if (PickTargetRules.isFinished(race)) return Optional.empty();
		var home = race.getHomeTeam().getShortName();
		if (race.getMatchday().isPicksOpen()) {
			return Optional.of("Picks are open and %s can still pick for %s. Close the picks of %s first"
					.formatted(home, name(race), race.getMatchday().getLabel()));
		}
		return picks.findByRaceId(race.getId()).filter(pick -> pick.getState() != PickState.APPROVED)
				.map(pick -> "The pick of %s for %s is not approved yet. Approve it first".formatted(home, name(race)));
	}

	private Optional<String> openPublication(Race race) {
		return publications.findByActiveRaceId(race.getId())
				.map(attempt -> "A Discord post with the settings of %s is not confirmed yet. Resolve it under Unconfirmed publications first".formatted(name(race)));
	}

	private Optional<String> runningLive(Race race) {
		if (!race.getResults().isEmpty()) return Optional.empty();
		var since = clock.instant().minus(LIVE);
		return Stream.of(liveEntries.stored(race.getId()).map(StoredLive::updatedAt), telemetry.snapshot(race.getId()).map(Telemetry::at))
				.flatMap(Optional::stream).filter(since::isBefore).findFirst()
				.map(at -> "Live scoring of %s is running. Save its results first".formatted(name(race)));
	}

	private static String name(Race race) {
		var label = RaceNumbering.label(race);
		return label == null ? "the race" : label;
	}
}
