package org.ctc.domain.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.ValidationException;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.PowerRanking;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchdayRepository;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.PowerRankingRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The power rankings of a season, one team order per stand from the pre-season to the last playoff round. */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PowerRankingService {

	public static final String PRE_SEASON = "Pre Season";

	private final PowerRankingRepository rankings;
	private final SeasonRepository seasons;
	private final SeasonTeamRepository seasonTeams;
	private final SeasonPhaseRepository phases;
	private final MatchdayRepository matchdays;
	private final PlayoffRepository playoffs;

	/** A point of the season; {@code phase} is null for the pre-season, whose ID is that of the season. */
	public record Stand(UUID id, String phase, String label, String subtitle, Matchday matchday, PlayoffRound round) {
	}

	public record StandLink(UUID id, String label, boolean active, boolean saved) {
	}

	public record PhaseStands(String phase, List<StandLink> stands) {
	}

	/** {@code ratingPosition} is the 1-based place of the team when the stand is sorted by rating. */
	public record RankedTeam(SeasonTeam seasonTeam, int ratingPosition) {
	}

	/** {@code basedOn} names the earlier stand an unsaved order comes from, null when it is sorted by rating. */
	public record View(Season season, Stand stand, List<PhaseStands> phases, StandLink previous, StandLink next,
	                   boolean saved, String basedOn, String subtitle, List<RankedTeam> teams) {
	}

	/** What a graphic or text shows: the teams in ranked order. */
	public record Sheet(Season season, UUID standId, String subtitle, List<SeasonTeam> teams) {
		public String title() {
			return "Power Rankings " + season.getYear();
		}
	}

	public record Saved(Sheet sheet, boolean changed) {
	}

	/** The requested stand, else the latest saved one, else the pre-season. */
	public View view(UUID seasonId, UUID standId) {
		var plan = plan(findSeason(seasonId));
		int index = plan.indexOf(standId).orElseGet(plan::latestSaved);
		var stand = plan.stands().get(index);
		var own = plan.saved().get(stand.id());
		var source = plan.source(index);
		var byRating = plan.shownByRating(index);
		var teams = plan.ordered(index).stream().map(team -> new RankedTeam(team, byRating.indexOf(team) + 1)).toList();
		return new View(plan.season(), stand, plan.phases(index),
				index == 0 ? null : plan.link(index - 1, index), index + 1 == plan.stands().size() ? null : plan.link(index + 1, index),
				own != null, own == null && source.isPresent() ? plan.stands().get(source.get()).label() : null,
				subtitle(stand, own), teams);
	}

	/** Stores the order; submitted teams that do not take part are ignored and missing ones are added at the end. */
	@Transactional
	public Saved save(UUID seasonId, UUID standId, String subtitle, List<UUID> teamIds) {
		var season = seasons.findByIdForUpdate(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
		var plan = plan(season);
		int index = plan.indexOf(standId).orElseThrow(() -> new EntityNotFoundException("Power ranking stand", standId));
		var stand = plan.stands().get(index);
		var teams = plan.ordered(index, teamIds);
		if (teams.isEmpty()) throw new ValidationException("Add teams to the season before saving power rankings");
		String ownSubtitle = subtitle == null || subtitle.isBlank() || subtitle.strip().equals(stand.subtitle()) ? null : subtitle.strip();
		if (ownSubtitle != null && ownSubtitle.length() > PowerRanking.MAX_SUBTITLE) {
			throw new ValidationException("The subtitle must not exceed " + PowerRanking.MAX_SUBTITLE + " characters");
		}
		String order = PowerRanking.joined(teams.stream().map(team -> team.getTeam().getId()).toList());
		if (order.length() > PowerRanking.MAX_TEAM_ORDER) throw new ValidationException("Too many teams for power rankings");

		var ranking = plan.saved().getOrDefault(stand.id(), new PowerRanking());
		boolean changed = !order.equals(ranking.getTeamOrder()) || !Objects.equals(ownSubtitle, ranking.getSubtitle());
		if (changed) {
			ranking.setSeason(season);
			ranking.setMatchday(stand.matchday());
			ranking.setPlayoffRound(stand.round());
			ranking.setSubtitle(ownSubtitle);
			ranking.setTeamOrder(order);
			rankings.save(ranking);
			log.info("Saved power rankings of season {} for stand {}", seasonId, stand.id());
		}
		return new Saved(new Sheet(season, stand.id(), subtitle(stand, ranking), teams), changed);
	}

	/** The submitted order as it would be saved. */
	public Sheet preview(UUID seasonId, UUID standId, String subtitle, List<UUID> teamIds) {
		var plan = plan(findSeason(seasonId));
		int index = plan.indexOf(standId).orElseThrow(() -> new EntityNotFoundException("Power ranking stand", standId));
		var stand = plan.stands().get(index);
		return new Sheet(plan.season(), stand.id(), subtitle == null || subtitle.isBlank() ? stand.subtitle() : subtitle.strip(),
				plan.ordered(index, teamIds));
	}

	/** The rankings a matchday posts: those of its stand, or of the round for a playoff race. */
	public Sheet sheet(Matchday matchday) {
		var plan = plan(matchday.getSeason());
		int index = plan.indexOf(standId(matchday)).orElseGet(() -> plan.stands().size() - 1);
		var stand = plan.stands().get(index);
		return new Sheet(plan.season(), stand.id(), subtitle(stand, plan.saved().get(stand.id())), plan.ordered(index));
	}

	public boolean savedAfter(Matchday matchday, LocalDateTime time) {
		var standId = standId(matchday);
		return time != null && rankings.findBySeasonId(matchday.getSeason().getId()).stream()
				.anyMatch(ranking -> ranking.standId().equals(standId) && ranking.getUpdatedAt() != null && ranking.getUpdatedAt().isAfter(time));
	}

	/** The stand of the race and every earlier one, latest first. */
	public List<UUID> standsUpTo(Race race) {
		if (race.getMatchday() == null) return List.of();
		var stands = stands(race.getMatchday().getSeason()).stream().map(Stand::id).toList();
		var own = race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getRound().getId() : race.getMatchday().getId();
		int index = stands.indexOf(own);
		return index < 0 ? List.of() : stands.subList(0, index + 1).reversed();
	}

	private static UUID standId(Matchday matchday) {
		return matchday.getRaces().stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst()
				.map(matchup -> matchup.getRound().getId()).orElse(matchday.getId());
	}

	private static String subtitle(Stand stand, PowerRanking saved) {
		return saved == null || saved.getSubtitle() == null ? stand.subtitle() : saved.getSubtitle();
	}

	private Season findSeason(UUID seasonId) {
		return seasons.findById(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
	}

	private Plan plan(Season season) {
		var stands = stands(season);
		var saved = rankings.findBySeasonId(season.getId()).stream()
				.collect(Collectors.toMap(PowerRanking::standId, Function.identity(), (first, second) -> first));
		return new Plan(season, stands, saved, seasonTeams.findBySeasonId(season.getId()), fielded(stands));
	}

	private List<Stand> stands(Season season) {
		var stands = new ArrayList<Stand>();
		stands.add(new Stand(season.getId(), null, PRE_SEASON, PRE_SEASON, null, null));
		for (var phase : phases.findBySeasonIdOrderBySortIndex(season.getId())) {
			if (phase.isBracket()) {
				playoffs.findByPhaseId(phase.getId()).stream().flatMap(playoff -> playoff.getRounds().stream())
						.sorted(Comparator.comparingInt(PlayoffRound::getRoundIndex)
								.thenComparing(Comparator.comparingInt(PlayoffRound::getBestPlace).reversed()))
						.forEach(round -> stands.add(new Stand(round.getId(), phase.title(), round.getLabel(), subtitle(phase, round), null, round)));
			} else {
				matchdays.findByPhaseIdOrderBySortIndexAsc(phase.getId()).forEach(matchday -> stands.add(new Stand(
						matchday.getId(), phase.title(), matchday.getLabelWithGroup(), matchday.getLabelWithGroup(), matchday, null)));
			}
		}
		return stands;
	}

	/** Two brackets can both have a "Final", so a placement round also names its bracket. */
	private static String subtitle(SeasonPhase phase, PlayoffRound round) {
		return phase.getPhaseType() == PhaseType.PLACEMENT ? phase.title() + " · " + round.getLabel() : round.getLabel();
	}

	private record Span(int first, int last) {
	}

	/** The first and last stand in which each team has a match. */
	private static Map<UUID, Span> fielded(List<Stand> stands) {
		var spans = new HashMap<UUID, Span>();
		for (int i = 0; i < stands.size(); i++) {
			var stand = stands.get(i);
			Stream<Team> teams = Stream.empty();
			if (stand.matchday() != null) {
				teams = stand.matchday().getMatches().stream().flatMap(match -> Stream.of(match.getHomeTeam(), match.getAwayTeam()).filter(Objects::nonNull));
			} else if (stand.round() != null) {
				teams = stand.round().getMatchups().stream().flatMap(matchup -> Stream.of(matchup.getTeam1(), matchup.getTeam2()).filter(Objects::nonNull));
			}
			int index = i;
			teams.forEach(team -> spans.merge(team.getId(), new Span(index, index), (known, now) -> new Span(known.first(), now.last())));
		}
		return spans;
	}

	/** Everything needed to answer for one season which teams a stand shows and in which order. */
	private record Plan(Season season, List<Stand> stands, Map<UUID, PowerRanking> saved, List<SeasonTeam> all, Map<UUID, Span> fielded) {

		Optional<Integer> indexOf(UUID standId) {
			for (int i = 0; i < stands.size(); i++) {
				if (stands.get(i).id().equals(standId)) return Optional.of(i);
			}
			return Optional.empty();
		}

		int latestSaved() {
			return source(stands.size() - 1).orElse(0);
		}

		/** The latest saved stand up to {@code index}. */
		Optional<Integer> source(int index) {
			for (int i = index; i >= 0; i--) {
				if (saved.containsKey(stands.get(i).id())) return Optional.of(i);
			}
			return Optional.empty();
		}

		StandLink link(int index, int active) {
			var stand = stands.get(index);
			return new StandLink(stand.id(), stand.label(), index == active, saved.containsKey(stand.id()));
		}

		List<PhaseStands> phases(int active) {
			var grouped = new LinkedHashMap<String, List<StandLink>>();
			for (int i = 0; i < stands.size(); i++) {
				grouped.computeIfAbsent(Objects.requireNonNullElse(stands.get(i).phase(), ""), name -> new ArrayList<>()).add(link(i, active));
			}
			return grouped.entrySet().stream()
					.map(entry -> new PhaseStands(entry.getKey().isEmpty() ? null : entry.getKey(), entry.getValue())).toList();
		}

		List<SeasonTeam> shownByRating(int index) {
			var ids = all.stream().map(entry -> entry.getTeam().getId()).collect(Collectors.toSet());
			return all.stream()
					.filter(entry -> entry.getTeam().getSubTeams().stream().noneMatch(sub -> ids.contains(sub.getId())))
					.filter(entry -> firstStand(entry) <= index && index <= lastStand(entry))
					.sorted(Comparator.comparing(SeasonTeam::getRating, Comparator.nullsLast(Comparator.<Integer>reverseOrder()))
							.thenComparing(entry -> entry.getTeam().getShortName()))
					.toList();
		}

		private int firstStand(SeasonTeam entry) {
			var predecessors = predecessors(entry);
			if (predecessors.isEmpty()) return 0;
			int taken = predecessors.stream().mapToInt(before -> Math.max(lastStand(before) + 1, firstStand(before))).max().orElse(0);
			var span = fielded.get(entry.getTeam().getId());
			return span == null ? taken : Math.min(taken, span.first());
		}

		/** A replaced team stays until its last match; the team that started the season is always part of the pre-season. */
		private int lastStand(SeasonTeam entry) {
			if (!entry.isReplaced()) return Integer.MAX_VALUE;
			var span = fielded.get(entry.getTeam().getId());
			if (span != null) return span.last();
			return predecessors(entry).isEmpty() ? 0 : -1;
		}

		private List<SeasonTeam> predecessors(SeasonTeam entry) {
			return all.stream().filter(other -> other.isReplaced() && other.getSuccessor().getId().equals(entry.getId())).toList();
		}

		List<SeasonTeam> ordered(int index) {
			return ordered(index, source(index).map(i -> PowerRanking.parsed(saved.get(stands.get(i).id()).getTeamOrder())).orElse(List.of()));
		}

		/** The teams of the stand in the given order; a successor takes the place of its predecessor, the rest follows by rating. */
		List<SeasonTeam> ordered(int index, Collection<UUID> order) {
			var shown = new LinkedHashMap<UUID, SeasonTeam>();
			shownByRating(index).forEach(entry -> shown.put(entry.getTeam().getId(), entry));
			var known = all.stream().collect(Collectors.toMap(entry -> entry.getTeam().getId(), Function.identity(), (first, second) -> first));
			var ordered = new ArrayList<SeasonTeam>();
			for (var teamId : order) {
				var entry = shown.remove(teamId);
				for (var gone = known.get(teamId); entry == null && gone != null && gone.isReplaced(); gone = gone.getSuccessor()) {
					var successor = gone.getSuccessor().getTeam().getId();
					if (!order.contains(successor)) entry = shown.remove(successor);
				}
				if (entry != null) ordered.add(entry);
			}
			ordered.addAll(shown.values());
			return List.copyOf(ordered);
		}
	}
}
