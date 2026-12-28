package org.ctc.admin.service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PickTargetRules;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.HomeSideChecks;
import org.ctc.domain.service.PlayoffCarSelectionService;
import org.ctc.domain.service.PlayoffHomeSides;
import org.ctc.domain.service.ScoreWriteLockService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Swaps home and away of a pairing by hand; drivers, results, penalties and decisions stay with their teams. */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeSideSwapService {

	private static final String TWO_TEAMS = "Home and away can only be swapped between two teams";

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
	private final ScoreWriteLockService scoreLocks;
	private final PlayoffCarSelectionService playoffSelections;
	private final HomeSideChecks checks;

	/**
	 * Swaps the sides of the match and all its races; a match that belongs to a playoff matchup is swapped with it.
	 * {@code expectedHome} is the team the page showed at home, so that a repeated request does not swap back.
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Swapped swapMatch(UUID matchId, UUID expectedHome) {
		scoreLocks.lockMatch(matchId);
		var match = matches.findById(matchId).orElseThrow(() -> new EntityNotFoundException("Match", matchId));
		if (!match.hasTwoTeams()) {
			throw new BusinessRuleException(TWO_TEAMS);
		}
		var legs = races.findByMatchId(matchId);
		requireStillAtHome(match.homeTeamOfFirstRace(), expectedHome);
		var matchup = legs.stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst();
		if (matchup.isPresent()) {
			return swapLocked(matchup.get());
		}
		requireSwappable(match.getMatchday().getSeason(), legs);
		turn(match, legs);
		log.info("Swapped home and away of match {}", matchId);
		return new Swapped(match.homeTeamOfFirstRace().getShortName(), legs.size() > 1);
	}

	/** Swaps the sides of all races of the matchup and of those still to be added; its bracket slots stay. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public Swapped swapMatchup(UUID matchupId, UUID expectedHome) {
		var matchup = locked(matchupId);
		requireStillAtHome(homeOfRace1(matchup), expectedHome);
		return swapLocked(matchup);
	}

	/** Keeps the current sides of a matchup by hand, so that changed seeds no longer turn it. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public String confirmMatchup(UUID matchupId, UUID expectedHome) {
		var matchup = locked(matchupId);
		var home = homeOfRace1(matchup);
		requireStillAtHome(home, expectedHome);
		matchup.setManualTeam2Home(PlayoffHomeSides.startsWithTeam2(matchup, races.findByPlayoffMatchupId(matchupId), seedNumbers(matchup)));
		log.info("Confirmed home and away of playoff matchup {}", matchupId);
		return "%s stays at home%s, whatever the seeds say".formatted(home.getShortName(), RaceNumbering.isNumbered(matchup) ? " in race 1" : "");
	}

	private PlayoffMatchup locked(UUID matchupId) {
		var matchup = matchups.findById(matchupId).orElseThrow(() -> new EntityNotFoundException("PlayoffMatchup", matchupId));
		playoffSelections.lock(matchup.getRound().getPlayoff());
		if (!matchup.isReady() || matchup.isBye()) {
			throw new BusinessRuleException(TWO_TEAMS);
		}
		return matchup;
	}

	private Swapped swapLocked(PlayoffMatchup matchup) {
		var legs = races.findByPlayoffMatchupId(matchup.getId());
		requireSwappable(matchup.getRound().getPlayoff().getSeason(), legs);
		var seedNumbers = seedNumbers(matchup);
		boolean team2First = !PlayoffHomeSides.startsWithTeam2(matchup, legs, seedNumbers);
		boolean sideOfTheSeeds = team2First == PlayoffHomeSides.team2IsBetterSeeded(matchup.getTeam1(), matchup.getTeam2(), seedNumbers);
		// Swapping back ends the decision by hand, so the matchup follows the seeds again.
		matchup.setManualTeam2Home(matchup.getManualTeam2Home() != null && sideOfTheSeeds ? null : team2First);
		legs.stream().map(Race::getMatch).filter(Objects::nonNull).distinct()
				.forEach(match -> turn(match, legs.stream().filter(race -> match.equals(race.getMatch())).toList()));
		legs.stream().filter(race -> race.getMatch() == null).forEach(race -> race.seatPlayoffTeams(!race.hasTeamOverrides()));
		log.info("Swapped home and away of playoff matchup {}", matchup.getId());
		return new Swapped(PlayoffHomeSides.homeOfRace1(matchup, legs, seedNumbers).getShortName(), RaceNumbering.isNumbered(matchup));
	}

	private Team homeOfRace1(PlayoffMatchup matchup) {
		return PlayoffHomeSides.homeOfRace1(matchup, races.findByPlayoffMatchupId(matchup.getId()), seedNumbers(matchup));
	}

	private Map<UUID, Integer> seedNumbers(PlayoffMatchup matchup) {
		return PlayoffHomeSides.seedNumbers(seeds.findByPlayoffId(matchup.getRound().getPlayoff().getId()));
	}

	private static void requireStillAtHome(Team home, UUID expected) {
		if (!home.getId().equals(expected)) {
			throw new BusinessRuleException("Nothing was changed, because the sides have changed since this page was opened. %s is at home now"
					.formatted(home.getShortName()));
		}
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
		for (var race : TieBreakRule.ordered(legs)) {
			openPick(race).or(() -> checks.running(race)).ifPresent(HomeSideSwapService::refuse);
		}
		checks.conflict(season, legs).ifPresent(HomeSideSwapService::refuse);
	}

	private static void refuse(String reason) {
		throw new BusinessRuleException(reason);
	}

	/** An approved pick stays with the team that made it, but the home team can still change an open one. */
	private Optional<String> openPick(Race race) {
		if (PickTargetRules.isFinished(race)) return Optional.empty();
		var pick = picks.findByRaceId(race.getId());
		if (pick.isPresent() && pick.get().isOfAwayTeam(race)) return Optional.empty();
		var name = HomeSideChecks.name(race);
		if (race.getMatchday().isPicksOpen()) {
			return Optional.of("Picks are open and %s can still pick for %s. Close the picks of %s first"
					.formatted(race.getHomeTeam().getShortName(), name, race.getMatchday().getLabel()));
		}
		return pick.filter(HomeSideChecks::isPending)
				.map(open -> "The pick of %s for %s is not approved yet. Approve it first".formatted(open.getTeam().getShortName(), name));
	}
}
