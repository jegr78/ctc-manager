package org.ctc.domain.model;

import jakarta.persistence.*;
import org.ctc.domain.service.StoredFileCleanup;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@EntityListeners(StoredFileCleanup.class)
@Table(name = "seasons")
@org.hibernate.annotations.DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"phases", "seasonDrivers", "seasonTeams", "cars", "tracks", "carPoolEntries"})
public class Season extends BaseEntity {
    public static final int LINEUP_SIZE_DEFAULT = 6;
    public static final int LINEUP_SIZE_MAX = 12;

    @Enumerated(EnumType.STRING)
    @Column(name = "lobby_rules_profile", nullable = false, length = 16)
    private LobbyRulesProfile lobbyRulesProfile = LobbyRulesProfile.LEGACY;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotBlank
	@Column(nullable = false)
	private String name;

	@Column(name = "season_year", nullable = false)
	private int year;

	@Column(name = "season_number", nullable = false)
	private int number;

	private String description;

    @Column(name = "rulebook_url", length = SeasonDocumentLinks.MAX_LENGTH)
    private String rulebookUrl;

    @Column(name = "racing_etiquette_url", length = SeasonDocumentLinks.MAX_LENGTH)
    private String racingEtiquetteUrl;

	@Column(nullable = false)
	private boolean active;

    @Column(name = "lineup_size", nullable = false)
    private int lineupSize = LINEUP_SIZE_DEFAULT;

    @Enumerated(EnumType.STRING)
    @Column(name = "race_distance_unit", nullable = false, length = 16)
    private RaceDistanceUnit raceDistanceUnit = RaceDistanceUnit.LAPS;

    @Column(name = "home_selections_once", nullable = false)
    private boolean homeSelectionsOnce = true;

    @Column(name = "signup_open", nullable = false)
    private boolean signupOpen;

    @Convert(converter = UtcInstantConverter.class)
    @Column(name = "signup_closes_at")
    private Instant signupClosesAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "car_pool_mode", nullable = false, length = 24)
    private CarPoolMode carPoolMode = CarPoolMode.FIXED_CARS;

    @Enumerated(EnumType.STRING)
    @Column(name = "car_pool_state", nullable = false, length = 16)
    private CarPoolState carPoolState = CarPoolState.DRAFT;

    @OneToMany(mappedBy = "season", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortIndex ASC")
    private List<SeasonCarPoolEntry> carPoolEntries = new ArrayList<>();

	@Column(name = "discord_race_results_thread_id", length = 32)
	private String discordRaceResultsThreadId;

	@Column(name = "discord_standings_thread_id", length = 32)
	private String discordStandingsThreadId;

	@OneToMany(mappedBy = "season", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("sortIndex ASC")
	private List<SeasonPhase> phases = new ArrayList<>();

	@OneToMany(mappedBy = "season", cascade = CascadeType.ALL, orphanRemoval = true)
	private List<SeasonDriver> seasonDrivers = new ArrayList<>();

	@OneToMany(mappedBy = "season", cascade = CascadeType.ALL, orphanRemoval = true)
	private List<SeasonTeam> seasonTeams = new ArrayList<>();

	@ManyToMany
	@JoinTable(name = "season_cars",
			joinColumns = @JoinColumn(name = "season_id"),
			inverseJoinColumns = @JoinColumn(name = "car_id"))
	@OrderBy("manufacturer ASC, name ASC")
	private List<Car> cars = new ArrayList<>();

	@ManyToMany
	@JoinTable(name = "season_tracks",
			joinColumns = @JoinColumn(name = "season_id"),
			inverseJoinColumns = @JoinColumn(name = "track_id"))
	@OrderBy("name ASC")
	private List<Track> tracks = new ArrayList<>();

	/** Oldest first: by year, then number, with the ID as a stable tie-breaker. */
	public static final Comparator<Season> CHRONOLOGICAL = Comparator.comparingInt(Season::getYear)
			.thenComparingInt(Season::getNumber).thenComparing(Season::getId, Comparator.nullsFirst(Comparator.naturalOrder()));

	/** Whether a home team may take a car and a track only once; a category pool always works that way. */
	public boolean limitsHomeSelections() { return homeSelectionsOnce || carPoolMode == CarPoolMode.CATEGORY_POOL; }

	public boolean acceptsSignups(Instant now) { return new SignupWindow(signupOpen, signupClosesAt).accepts(now); }

	public Season(String name) {
		this.name = name;
	}

	public Season(String name, int year, int number) {
		this.name = name;
		this.year = year;
		this.number = number;
	}

	/**
	 * The name shown to the public: the description when it names the year, such as "Season 1 - 2023", else the
	 * season name with its year.
	 */
	public String title() {
		var ownYear = String.valueOf(year);
		if (description != null && description.contains(ownYear)) return description.strip();
		return name.contains(ownYear) ? name : name + " (" + ownYear + ")";
	}

	public String getDisplayLabel() {
		return year + " | #" + number + " | " + name;
	}

	/**
	 * Convenience method: returns the list of Teams participating in this season,
	 * ordered by short name. Derived from the seasonTeams association.
	 */
	public List<Team> getTeams() {
		return seasonTeams.stream()
				.map(SeasonTeam::getTeam)
				.sorted(Comparator.comparing(Team::getShortName))
				.collect(Collectors.toCollection(ArrayList::new));
	}

	/**
	 * Convenience method: returns all matchdays across all phases of this season,
	 * sorted first by phase sortIndex, then by matchday sortIndex. Derived from the phases association.
	 */
	public List<Matchday> getMatchdays() {
		return phases.stream()
				.flatMap(p -> p.getMatchdays().stream())
				.sorted(Comparator.comparingInt((Matchday m) -> m.getPhase().getSortIndex())
						.thenComparingInt(Matchday::getSortIndex))
				.toList();
	}

	/**
	 * Convenience method: adds a team to this season by creating a SeasonTeam entry.
	 * Does nothing if the team is already registered for this season.
	 */
	public void addTeam(Team team) {
		boolean alreadyPresent = seasonTeams.stream()
				.anyMatch(st -> st.getTeam().getId().equals(team.getId()));
		if (!alreadyPresent) {
			seasonTeams.add(new SeasonTeam(this, team));
		}
	}

	/**
	 * Convenience method: removes a team from this season by removing the SeasonTeam entry.
	 */
	public void removeTeam(Team team) {
		seasonTeams.removeIf(st -> st.getTeam().getId().equals(team.getId()));
	}

	/**
	 * Convenience method: removes a team by ID from this season.
	 */
	public void removeTeamById(UUID teamId) {
		seasonTeams.removeIf(st -> st.getTeam().getId().equals(teamId));
	}

	/**
	 * Convenience method: checks if this season contains the given team.
	 */
	public boolean containsTeam(Team team) {
		return seasonTeams.stream().anyMatch(st -> st.getTeam().getId().equals(team.getId()));
	}

	/**
	 * Convenience method: finds the SeasonTeam entry for the given team.
	 */
	public Optional<SeasonTeam> findSeasonTeam(Team team) {
		return seasonTeams.stream()
				.filter(st -> st.getTeam().getId().equals(team.getId()))
				.findFirst();
	}

	/**
	 * Returns only active (non-replaced) teams, ordered by short name.
	 */
	public List<Team> getActiveTeams() {
		return seasonTeams.stream()
				.filter(st -> !st.isReplaced())
				.map(SeasonTeam::getTeam)
				.sorted(Comparator.comparing(Team::getShortName))
				.collect(Collectors.toCollection(ArrayList::new));
	}

	/**
	 * Returns eligible teams for match pairings: filters out parent teams
	 * that have sub-teams in the season (only sub-teams compete).
	 */
	public List<Team> getEligibleTeams() {
		return eligibleTeams(seasonTeams);
	}

	/** {@link #getEligibleTeams()} for the season's teams read by the caller. */
	public static List<Team> eligibleTeams(java.util.Collection<SeasonTeam> seasonTeams) {
		List<Team> activeTeams = seasonTeams.stream().filter(st -> !st.isReplaced()).map(SeasonTeam::getTeam)
				.sorted(Comparator.comparing(Team::getShortName)).toList();
		Set<UUID> parentIdsWithSubs = activeTeams.stream()
				.filter(Team::isSubTeam)
				.map(t -> t.getParentTeam().getId())
				.collect(Collectors.toSet());
		return activeTeams.stream()
				.filter(t -> !parentIdsWithSubs.contains(t.getId()))
				.collect(Collectors.toCollection(ArrayList::new));
	}

	/** The team that holds {@code team}'s results in this season: its final successor, or the team itself. */
	public Team activeTeam(Team team) {
		return seasonTeams.stream()
				.filter(st -> st.isReplaced() && st.getTeam().getId().equals(team.getId()))
				.map(st -> st.getActiveSeasonTeam().getTeam())
				.findFirst().orElse(team);
	}

	/** The teams that took over from {@code team} in this season, in order; empty for a team that was not replaced. */
	public List<Team> successors(Team team) {
		var chain = new ArrayList<Team>();
		var next = seasonTeams.stream().filter(st -> st.getTeam().getId().equals(team.getId())).findFirst()
				.map(SeasonTeam::getSuccessor).orElse(null);
		while (next != null && !chain.contains(next.getTeam()) && chain.size() < seasonTeams.size()) {
			chain.add(next.getTeam());
			next = next.getSuccessor();
		}
		return chain;
	}

	/**
	 * Builds a map from replaced team IDs to their final active successor team ID.
	 */
	public Map<UUID, UUID> buildSuccessionMap() {
		Map<UUID, UUID> map = new HashMap<>();
		for (SeasonTeam st : seasonTeams) {
			if (st.isReplaced()) {
				UUID activeTeamId = st.getActiveSeasonTeam().getTeam().getId();
				map.put(st.getTeam().getId(), activeTeamId);
			}
		}
		return map;
	}
}
