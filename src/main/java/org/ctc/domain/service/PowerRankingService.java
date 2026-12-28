package org.ctc.domain.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
import org.ctc.domain.model.PowerRanking.Entry;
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

/**
 * The power rankings of a season: team order and ratings per stand, for the pre-season, after each matchday of the regular
 * season and once at the end of the season. The pre-season uses the ratings of the season.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PowerRankingService {

	public static final String PRE_SEASON = "Pre Season";
	public static final String POST_SEASON = "Post Season";
	public static final String FINAL = "Final Ranking";

	private final PowerRankingRepository rankings;
	private final SeasonRepository seasons;
	private final SeasonTeamRepository seasonTeams;
	private final SeasonPhaseRepository phases;
	private final MatchdayRepository matchdays;
	private final PlayoffRepository playoffs;

	/**
	 * A point of the season; {@code phase} is null for the pre-season, whose ID is that of the season. The final stand is
	 * stored with the last round or matchday after the regular season. Stands of one step are played at the same time.
	 */
	public record Stand(UUID id, String phase, String label, String subtitle, Matchday matchday, PlayoffRound round, int step) {
		public boolean afterMatchday() {
			return phase != null && !isFinal();
		}

		boolean isFinal() {
			return POST_SEASON.equals(phase) && FINAL.equals(label);
		}
	}

	public record StandLink(UUID id, String label, boolean active, boolean saved) {
	}

	public record PhaseStands(String phase, List<StandLink> stands) {
	}

	public record RankedTeam(SeasonTeam seasonTeam, Integer rating) {
	}

	/**
	 * {@code basedOn} names the earlier stand an unsaved order comes from, null when it is sorted by rating. The teams in
	 * {@code joining} take over right after the stand, which holds the rating they start with.
	 */
	public record View(Season season, Stand stand, List<PhaseStands> phases, StandLink previous, StandLink next,
	                   boolean saved, String basedOn, String subtitle, List<RankedTeam> teams, List<RankedTeam> joining) {
	}

	/** What a graphic or text shows: the teams in ranked order. {@code savedState} is null when that is not the saved ranking. */
	public record Sheet(Season season, UUID standId, String subtitle, List<SeasonTeam> teams, String savedState) {
		public String title() {
			return "Power Rankings " + season.getYear();
		}
	}

	/** {@code outdated} are the stands whose kept graphics no longer show their rankings. */
	public record Saved(Sheet sheet, List<UUID> outdated) {
	}

	/** Every season, newest first. */
	public List<Season> seasons() {
		return seasons.findAll().stream().sorted(Season.CHRONOLOGICAL.reversed()).toList();
	}

	/** The season of the page: the named one, that of an older link with year and number, or the active one. */
	public Optional<View> open(UUID seasonId, UUID standId, Integer year, Integer number) {
		return seasons().stream().filter(season -> {
			if (seasonId != null) return season.getId().equals(seasonId);
			if (year != null && number != null) return season.getYear() == year && season.getNumber() == number;
			return season.isActive();
		}).findFirst().map(season -> view(season.getId(), standId));
	}

	/** The requested stand, else the latest saved one, else the pre-season. */
	public View view(UUID seasonId, UUID standId) {
		var plan = plan(findSeason(seasonId));
		int index = plan.indexOf(standId).orElseGet(plan::latestSaved);
		var stand = plan.stands().get(index);
		var own = plan.saved().get(stand.id());
		var source = plan.source(index);
		var teams = plan.ordered(index).stream().map(team -> new RankedTeam(team, plan.rating(team, index))).toList();
		return new View(plan.season(), stand, plan.phases(index),
				index == 0 ? null : plan.link(index - 1, index), index + 1 == plan.stands().size() ? null : plan.link(index + 1, index),
				own != null, own == null && source.isPresent() ? plan.stands().get(source.get()).label() : null,
				subtitle(stand, own), teams,
				plan.joining(index).stream().map(team -> new RankedTeam(team, team.getRating())).toList());
	}

	/**
	 * Stores order and ratings. Submitted teams that do not take part are ignored and missing ones are added at the
	 * end; a team without an entry in {@code ratings} keeps the rating the stand shows.
	 */
	@Transactional
	public Saved save(UUID seasonId, UUID standId, String subtitle, List<UUID> teamIds, Map<UUID, Integer> ratings) {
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
		boolean seasonRatings = index == 0;
		var entered = teams.stream().map(team -> {
			var teamId = team.getTeam().getId();
			return new Entry(teamId, !seasonRatings, seasonRatings ? null : ratings.containsKey(teamId) ? ratings.get(teamId) : plan.rating(team, index));
		}).toList();
		if (Stream.concat(ratings.values().stream(), entered.stream().map(Entry::rating))
				.anyMatch(rating -> rating != null && (rating < 0 || rating > PowerRanking.MAX_RATING))) {
			throw new ValidationException("A rating must be between 0 and " + PowerRanking.MAX_RATING);
		}
		boolean seasonRatingsChanged = updateSeasonRatings(seasonRatings ? Stream.concat(teams.stream(), plan.joining(index).stream()).toList()
				: plan.joining(index), ratings);
		String entries = PowerRanking.joined(plan.withHiddenParents(entered, stand.id()));
		if (entries.length() > PowerRanking.MAX_TEAMS_LENGTH) throw new ValidationException("Too many teams for power rankings");

		var ranking = plan.saved().getOrDefault(stand.id(), new PowerRanking());
		boolean sameGraphic = teams.equals(plan.ordered(index)) && Objects.equals(ownSubtitle, ranking.getSubtitle());
		if (!entries.equals(ranking.getTeams()) || !Objects.equals(ownSubtitle, ranking.getSubtitle())) {
			ranking.setSeason(season);
			ranking.setMatchday(stand.matchday());
			ranking.setPlayoffRound(stand.round());
			ranking.setSubtitle(ownSubtitle);
			ranking.setTeams(entries);
			rankings.save(ranking);
			log.info("Saved power rankings of season {} for stand {}", seasonId, stand.id());
		}
		var outdated = sameGraphic && !seasonRatingsChanged ? List.<UUID>of() : plan.standsFollowing(index);
		return new Saved(new Sheet(season, stand.id(), subtitle(stand, ranking), teams, savedState(seasonId)), outdated);
	}

	private boolean updateSeasonRatings(List<SeasonTeam> teams, Map<UUID, Integer> ratings) {
		var changed = teams.stream().filter(team -> ratings.containsKey(team.getTeam().getId())
				&& !Objects.equals(team.getRating(), ratings.get(team.getTeam().getId()))).toList();
		changed.forEach(team -> team.setRating(ratings.get(team.getTeam().getId())));
		seasonTeams.saveAll(changed);
		return !changed.isEmpty();
	}

	/** The rating with which the matchday started, or the one after it; after the regular season always its last one. */
	public Integer ratingAt(SeasonTeam seasonTeam, Matchday matchday, boolean includingMatchday) {
		return ratingsAt(seasonTeam.getSeason(), matchday, includingMatchday).get(seasonTeam.getId());
	}

	/** {@link #ratingAt} for every team, by season team ID. */
	public Map<UUID, Integer> ratingsAt(Season season, Matchday matchday, boolean includingMatchday) {
		var plan = plan(season);
		if (isPostSeason(matchday)) return plan.ratings(plan.lastRegular());
		int own = plan.indexOf(matchday.getId()).orElseGet(() -> plan.stands().size() - 1);
		return plan.ratings(includingMatchday ? own : plan.before(own));
	}

	/** The latest rating of every team, by season team ID. */
	public Map<UUID, Integer> currentRatings(Season season) {
		var plan = plan(season);
		return plan.ratings(plan.stands().size() - 1);
	}

	/** The submitted order as it would be saved. */
	public Sheet preview(UUID seasonId, UUID standId, String subtitle, List<UUID> teamIds) {
		String savedState = savedState(seasonId);
		var plan = plan(findSeason(seasonId));
		int index = plan.indexOf(standId).orElseThrow(() -> new EntityNotFoundException("Power ranking stand", standId));
		var stand = plan.stands().get(index);
		var teams = plan.ordered(index, teamIds);
		String shown = subtitle == null || subtitle.isBlank() ? stand.subtitle() : subtitle.strip();
		boolean asSaved = teams.equals(plan.ordered(index)) && shown.equals(subtitle(stand, plan.saved().get(stand.id())));
		return new Sheet(plan.season(), stand.id(), shown, teams, asSaved ? savedState : null);
	}

	/** The rankings a matchday posts: those of its stand, or the final ones after the regular season. */
	public Sheet sheet(Matchday matchday) {
		String savedState = savedState(matchday.getSeason().getId());
		var plan = plan(matchday.getSeason());
		int index = plan.standOf(matchday).orElseThrow(() -> new EntityNotFoundException("Power ranking stand", matchday.getId()));
		var stand = plan.stands().get(index);
		return new Sheet(plan.season(), stand.id(), subtitle(stand, plan.saved().get(stand.id())), plan.ordered(index), savedState);
	}

	/** Whether the matchday would show the final rankings before they are saved. */
	public boolean isFinalRankingOpen(Matchday matchday) {
		if (!isPostSeason(matchday)) return false;
		var plan = plan(matchday.getSeason());
		return plan.standOf(matchday).map(index -> !plan.saved().containsKey(plan.stands().get(index).id())).orElse(true);
	}

	/** Whether the sheet still shows the saved rankings, read past the entities the caller has loaded. */
	public boolean isCurrent(Sheet sheet) {
		return sheet.savedState() != null && sheet.savedState().equals(savedState(sheet.season().getId()));
	}

	private String savedState(UUID seasonId) {
		return rankings.findStates(seasonId).stream().map(Arrays::toString).collect(Collectors.joining());
	}

	/** Whether the rankings the matchday shows, its own or those it starts with, were saved after that time. */
	public boolean savedAfter(Matchday matchday, LocalDateTime time) {
		var plan = plan(matchday.getSeason());
		return time != null && plan.standOf(matchday).flatMap(plan::source)
				.map(index -> plan.saved().get(plan.stands().get(index).id()).getUpdatedAt())
				.filter(saved -> saved.isAfter(time)).isPresent();
	}

	/** The stand of the race and every earlier one, latest first; a race after the regular season does not see the final one. */
	public List<UUID> standsUpTo(Race race) {
		if (race.getMatchday() == null) return List.of();
		boolean postSeason = isPostSeason(race.getMatchday());
		var season = race.getMatchday().getSeason();
		var stands = stands(season, phases.findBySeasonIdOrderBySortIndex(season.getId())).stream().filter(stand -> !postSeason || !stand.isFinal()).map(Stand::id).toList();
		int index = postSeason ? stands.size() - 1 : stands.indexOf(race.getMatchday().getId());
		return index < 0 ? List.of() : stands.subList(0, index + 1).reversed();
	}

	private static boolean isPostSeason(Matchday matchday) {
		return matchday.getPhase().getPhaseType() != PhaseType.REGULAR;
	}

	private static String subtitle(Stand stand, PowerRanking saved) {
		return saved == null || saved.getSubtitle() == null ? stand.subtitle() : saved.getSubtitle();
	}

	private Season findSeason(UUID seasonId) {
		return seasons.findById(seasonId).orElseThrow(() -> new EntityNotFoundException("Season", seasonId));
	}

	private Plan plan(Season season) {
		var all = phases.findBySeasonIdOrderBySortIndex(season.getId());
		var stands = stands(season, all);
		var saved = rankings.findBySeasonId(season.getId()).stream()
				.collect(Collectors.toMap(PowerRanking::standId, Function.identity(), (first, second) -> first));
		moveFinalRanking(saved, stands.getLast());
		var teams = seasonTeams.findBySeasonId(season.getId());
		return new Plan(season, stands, saved, teams, fielded(all, stands, replacements(teams)));
	}

	/** A round or matchday added later can take over the final stand; the ranking saved before follows it. */
	private static void moveFinalRanking(Map<UUID, PowerRanking> saved, Stand last) {
		if (!last.isFinal() || saved.containsKey(last.id())) return;
		saved.values().stream()
				.filter(ranking -> ranking.getPlayoffRound() != null || ranking.getMatchday() != null && isPostSeason(ranking.getMatchday()))
				.max(Comparator.comparing(PowerRanking::getUpdatedAt)).ifPresent(ranking -> saved.put(last.id(), ranking));
	}

	private List<Stand> stands(Season season, List<SeasonPhase> all) {
		var stands = new ArrayList<Stand>();
		stands.add(new Stand(season.getId(), null, PRE_SEASON, PRE_SEASON, null, null, 0));
		all.stream().filter(phase -> phase.getPhaseType() == PhaseType.REGULAR).forEach(phase -> addMatchdays(stands, phase));
		finalStand(all, nextStep(stands, false)).ifPresent(stands::add);
		return stands;
	}

	/** One stand for everything after the regular season, kept with the final, or with the last matchday when no bracket is played. */
	private Optional<Stand> finalStand(List<SeasonPhase> all, int step) {
		var last = rounds(all).max(Comparator.comparing((PlayoffRound round) -> round.getPlayoff().getPhase().getPhaseType() == PhaseType.PLAYOFF)
				.thenComparing(PlayoffRound::getBestPlace, Comparator.reverseOrder())
				.thenComparing(round -> round.getMatchups().size(), Comparator.reverseOrder()));
		if (last.isPresent()) {
			return Optional.of(new Stand(last.get().getId(), POST_SEASON, FINAL, FINAL, null, last.get(), step));
		}
		return postSeasonMatchdays(all).reduce((earlier, later) -> later)
				.map(matchday -> new Stand(matchday.getId(), POST_SEASON, FINAL, FINAL, matchday, null, step));
	}

	private Stream<PlayoffRound> rounds(List<SeasonPhase> all) {
		return all.stream().filter(SeasonPhase::isBracket).flatMap(phase -> playoffs.findByPhaseId(phase.getId()).stream())
				.flatMap(playoff -> playoff.getRounds().stream());
	}

	private Stream<Matchday> postSeasonMatchdays(List<SeasonPhase> all) {
		return all.stream().filter(phase -> phase.getPhaseType() != PhaseType.REGULAR && !phase.isBracket())
				.flatMap(phase -> matchdays.findByPhaseIdOrderBySortIndexAsc(phase.getId()).stream());
	}

	private void addMatchdays(List<Stand> stands, SeasonPhase phase) {
		Matchday previous = null;
		for (var matchday : matchdays.findByPhaseIdOrderBySortIndexAsc(phase.getId()).stream()
				.sorted(Comparator.comparingInt(Matchday::getSortIndex).thenComparing(Matchday::getLabelWithGroup)).toList()) {
			boolean sameTime = previous != null && previous.getSortIndex() == matchday.getSortIndex();
			stands.add(new Stand(matchday.getId(), phase.title(), matchday.getLabelWithGroup(), matchday.getLabelWithGroup(), matchday, null,
					nextStep(stands, sameTime)));
			previous = matchday;
		}
	}

	private static int nextStep(List<Stand> stands, boolean sameTime) {
		return stands.getLast().step() + (sameTime ? 0 : 1);
	}

	private record Span(int first, int last) {
	}

	private static Map<UUID, LocalDate> replacements(List<SeasonTeam> teams) {
		return teams.stream().filter(team -> team.isReplaced() && team.getReplacedAt() != null)
				.collect(Collectors.toMap(team -> team.getTeam().getId(), SeasonTeam::getReplacedAt, (first, second) -> first));
	}

	/** Pairings of a replaced team that were neither played nor due before its replacement are left over in the schedule; a bye has the date of its matchday. */
	private static boolean plays(Team team, Map<UUID, LocalDate> replacements, boolean played, List<Race> own, List<Race> sameMatchday) {
		var replacedAt = replacements.get(team.getId());
		if (replacedAt == null || played || own.stream().anyMatch(race -> !race.getResults().isEmpty())) return true;
		var dated = own.stream().anyMatch(race -> race.getDateTime() != null) ? own : sameMatchday;
		return dated.stream().map(Race::getDateTime).filter(Objects::nonNull)
				.anyMatch(start -> start.atZone(ZoneId.systemDefault()).toLocalDate().isBefore(replacedAt));
	}

	/** The first and last stand in which each team has a match. */
	private Map<UUID, Span> fielded(List<SeasonPhase> all, List<Stand> stands, Map<UUID, LocalDate> replacements) {
		var spans = new HashMap<UUID, Span>();
		for (int i = 0; i < stands.size(); i++) {
			var stand = stands.get(i);
			Stream<Team> teams = Stream.empty();
			if (stand.isFinal()) {
				teams = Stream.concat(postSeasonMatchdays(all).flatMap(matchday -> playing(matchday, replacements)),
						rounds(all).flatMap(round -> playing(round, replacements)));
			} else if (stand.matchday() != null) {
				teams = playing(stand.matchday(), replacements);
			}
			int index = i;
			teams.forEach(team -> spans.merge(team.getId(), new Span(index, index), (known, now) -> new Span(known.first(), now.last())));
		}
		return spans;
	}

	private static Stream<Team> playing(Matchday matchday, Map<UUID, LocalDate> replacements) {
		return matchday.getMatches().stream().flatMap(match -> Stream.of(match.getHomeTeam(), match.getAwayTeam())
				.filter(Objects::nonNull).filter(team -> plays(team, replacements, match.getHomeScore() != null || match.getWalkoverTeam() != null, match.getRaces(), matchday.getRaces())));
	}

	private static Stream<Team> playing(PlayoffRound round, Map<UUID, LocalDate> replacements) {
		return round.getMatchups().stream().flatMap(matchup -> Stream.of(matchup.getTeam1(), matchup.getTeam2())
				.filter(Objects::nonNull).filter(team -> plays(team, replacements, matchup.isComplete(), matchup.getRaces(), matchup.getRaces())));
	}

	/** Everything needed to answer for one season which teams a stand shows and in which order. */
	private record Plan(Season season, List<Stand> stands, Map<UUID, PowerRanking> saved, List<SeasonTeam> all, Map<UUID, Span> fielded) {

		Optional<Integer> indexOf(UUID standId) {
			for (int i = 0; i < stands.size(); i++) {
				if (stands.get(i).id().equals(standId)) return Optional.of(i);
			}
			return Optional.empty();
		}

		/** The stand whose rankings a matchday shows. */
		Optional<Integer> standOf(Matchday matchday) {
			if (!isPostSeason(matchday)) return indexOf(matchday.getId());
			return stands.getLast().isFinal() ? Optional.of(stands.size() - 1) : Optional.empty();
		}

		int lastRegular() {
			return stands.getLast().isFinal() ? before(stands.size() - 1) : stands.size() - 1;
		}

		/** The last stand of an earlier step. */
		int before(int index) {
			int before = index;
			while (before > 0 && stands.get(before).step() == stands.get(index).step()) before--;
			return before;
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
			var entered = teamIds(all);
			var present = all.stream().filter(entry -> firstStand(entry) <= index && index <= lastStand(entry)).toList();
			var presentIds = teamIds(present);
			return present.stream()
					.filter(entry -> !hasSubTeamIn(entry, predecessors(entry).isEmpty() ? entered : presentIds))
					.sorted(Comparator.comparing((SeasonTeam entry) -> rating(entry, index), Comparator.nullsLast(Comparator.<Integer>reverseOrder()))
							.thenComparing(entry -> entry.getTeam().getShortName()))
					.toList();
		}

		List<SeasonTeam> joining(int index) {
			if (index + 1 >= stands.size()) return List.of();
			var now = shownByRating(index);
			return shownByRating(index + 1).stream().filter(entry -> !now.contains(entry)).toList();
		}

		private static Set<UUID> teamIds(List<SeasonTeam> entries) {
			return entries.stream().map(entry -> entry.getTeam().getId()).collect(Collectors.toSet());
		}

		/** Entries of parents that a sub-team hides by now keep place and rating, because they show again without it. */
		List<Entry> withHiddenParents(List<Entry> entered, UUID standId) {
			var ranking = saved.get(standId);
			if (ranking == null) return entered;
			var everyone = teamIds(all);
			var parents = all.stream().filter(entry -> hasSubTeamIn(entry, everyone)).map(entry -> entry.getTeam().getId()).collect(Collectors.toSet());
			var stored = PowerRanking.parsed(ranking.getTeams());
			var kept = new ArrayList<>(entered);
			for (int i = 0; i < stored.size(); i++) {
				var entry = stored.get(i);
				if (parents.contains(entry.teamId()) && entered.stream().noneMatch(shown -> shown.teamId().equals(entry.teamId()))) {
					kept.add(Math.min(i, kept.size()), entry);
				}
			}
			return kept;
		}

		private static boolean hasSubTeamIn(SeasonTeam entry, Set<UUID> teams) {
			return entry.getTeam().getSubTeams().stream().anyMatch(sub -> teams.contains(sub.getId()));
		}

		/** The stand itself and the later ones that start with its rankings. */
		List<UUID> standsFollowing(int index) {
			var following = new ArrayList<UUID>();
			for (int i = index; i < stands.size() && (i == index || !saved.containsKey(stands.get(i).id())); i++) following.add(stands.get(i).id());
			return following;
		}

		/** The rating of the nearest saved stand that lists the team, else that of the season. */
		Integer rating(SeasonTeam entry, int index) {
			for (int i = index; i > 0; i--) {
				var ranking = saved.get(stands.get(i).id());
				if (ranking == null) continue;
				var listed = PowerRanking.parsed(ranking.getTeams()).stream()
						.filter(team -> team.rated() && team.teamId().equals(entry.getTeam().getId())).findFirst();
				if (listed.isPresent()) return listed.get().rating();
			}
			return entry.getRating();
		}

		Map<UUID, Integer> ratings(int index) {
			var ratings = new HashMap<UUID, Integer>();
			all.forEach(entry -> ratings.put(entry.getId(), rating(entry, index)));
			return ratings;
		}

		private int firstStand(SeasonTeam entry) {
			var predecessors = predecessors(entry);
			if (predecessors.isEmpty()) return 0;
			int taken = predecessors.stream().mapToInt(before -> Math.max(lastStand(before) + 1, firstStand(before))).max().orElse(0);
			var span = fielded.get(entry.getTeam().getId());
			return span == null ? taken : Math.min(taken, span.first());
		}

		/**
		 * A replaced team stays until its last match, but the final ranking shows its successor; the team that started the
		 * season is always part of the pre-season.
		 */
		private int lastStand(SeasonTeam entry) {
			if (!entry.isReplaced()) return Integer.MAX_VALUE;
			var span = fielded.get(entry.getTeam().getId());
			if (span != null) return Math.min(span.last(), lastRegular());
			return predecessors(entry).isEmpty() ? 0 : -1;
		}

		private List<SeasonTeam> predecessors(SeasonTeam entry) {
			return all.stream().filter(other -> other.isReplaced() && other.getSuccessor().getId().equals(entry.getId())).toList();
		}

		List<SeasonTeam> ordered(int index) {
			return ordered(index, source(index).map(i -> PowerRanking.parsed(saved.get(stands.get(i).id()).getTeams()).stream().map(Entry::teamId).toList()).orElse(List.of()));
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
					if (order.contains(successor)) break;
					entry = shown.remove(successor);
				}
				if (entry != null) ordered.add(entry);
			}
			ordered.addAll(shown.values());
			return List.copyOf(ordered);
		}
	}
}
