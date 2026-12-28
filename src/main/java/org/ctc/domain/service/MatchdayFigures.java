package org.ctc.domain.service;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What a team card tells about a matchday: points and record, in a bracket also the seed. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MatchdayFigures {

	private static final Comparator<SeasonPhase> ORDER = Comparator.comparingInt(SeasonPhase::getSortIndex).thenComparing(SeasonPhase::getPhaseType);

	private final StandingsService standings;
	private final SeasonPhaseService phases;
	private final PlayoffMatchupRepository matchups;
	private final RaceRepository races;
	private final BracketSeeds seeds;

	/**
	 * The figures with which the matchday started, or including it. {@code matchup} tells matches of a bracket apart that share a
	 * matchday; null takes all matches that the team has there.
	 */
	public Figures at(Matchday matchday, PlayoffMatchup matchup, boolean including) {
		var phase = phases.findById(matchday.getPhase().getId());
		var season = phase.getSeason();
		var table = standings.tableAt(matchday, including);
		if (!phase.isBracket()) return new Figures(season, false, table, Map.of(), List.of(), List.of(), including);
		var earlier = season.getPhases().stream().filter(other -> other.isBracket() && ORDER.compare(other, phase) < 0)
				.flatMap(other -> matchups.findByRoundPlayoffPhaseIdAndWinnerIsNotNull(other.getId()).stream()).toList();
		var here = matchup != null ? List.of(matchup)
				: races.findByMatchdayId(matchday.getId()).stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).distinct().toList();
		return new Figures(season, true, table, seeds.of(matchday), earlier, here, including);
	}

	public record Figures(Season season, boolean bracket, List<TeamStanding> table, Map<UUID, Integer> seeds, List<PlayoffMatchup> earlier,
	                      List<PlayoffMatchup> here, boolean including) {

		/** The stored seed, null without one. */
		public Integer seed(Team team) {
			return seeds.get(team.getId());
		}

		/**
		 * The standing in the regular phase. A bracket adds the wins and losses of its matches so far, while the points stay. A replaced
		 * team has the figures of its successor.
		 */
		public Optional<TeamStanding> standing(Team team) {
			var active = season.activeTeam(team);
			var regular = table.stream().filter(standing -> standing.getTeam().getId().equals(active.getId())).findFirst();
			if (!bracket) return regular;
			var figures = new TeamStanding(active);
			regular.ifPresent(figures::merge);
			var own = here.stream().filter(matchup -> BracketPath.playsIn(matchup, season, active.getId())).toList();
			Stream.of(earlier, BracketPath.to(own, including)).flatMap(Collection::stream).filter(matchup -> matchup.getLoser() != null).forEach(matchup -> {
				if (season.activeTeam(matchup.getWinner()).getId().equals(active.getId())) figures.addWin();
				else if (season.activeTeam(matchup.getLoser()).getId().equals(active.getId())) figures.addLoss();
			});
			return Optional.of(figures);
		}
	}
}
