package org.ctc.domain.model;

import jakarta.persistence.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "season_phases")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"season", "groups", "matchdays", "raceScoring", "matchScoring"})
public class SeasonPhase extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "season_id", nullable = false)
	private Season season;

	@Column(nullable = false)
	private int sortIndex;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private PhaseType phaseType;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private PhaseLayout layout;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private SeasonFormat format = SeasonFormat.LEAGUE;

	private String label;

	private LocalDate startDate;

	private LocalDate endDate;

	private Integer totalRounds;

	@Column(nullable = false)
	private int legs = 1;

	@Column(name = "tie_break_race_winner", nullable = false)
	private boolean tieBreakRaceWinner;

	@Column(name = "event_duration_minutes")
	private Integer eventDurationMinutes;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "race_scoring_id")
	private RaceScoring raceScoring;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "match_scoring_id")
	private MatchScoring matchScoring;

	@OneToMany(mappedBy = "phase", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("sortIndex ASC")
	private List<SeasonPhaseGroup> groups = new ArrayList<>();

	@OneToMany(mappedBy = "phase", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("sortIndex ASC")
	private List<Matchday> matchdays = new ArrayList<>();

	/** True when a {@link Playoff} holds the pairings of this phase, so it has no standings table. */
	public boolean isBracket() {
		return phaseType == PhaseType.PLAYOFF || layout == PhaseLayout.BRACKET;
	}

	/** The label, or a readable name of the phase type without one. */
	public String title() {
		if (label != null && !label.isBlank()) return label;
		return switch (phaseType) {
			case REGULAR -> "Regular season";
			case PLAYOFF -> "Playoff";
			case PLACEMENT -> "Placement";
		};
	}

	public SeasonPhase(Season season, PhaseType phaseType, PhaseLayout layout, int sortIndex) {
		this.season = season;
		this.phaseType = phaseType;
		this.layout = layout;
		this.sortIndex = sortIndex;
	}
}
