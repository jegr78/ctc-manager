package org.ctc.domain.model;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.*;
import org.ctc.domain.service.StoredFileCleanup;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.*;

@Entity
@EntityListeners(StoredFileCleanup.class)
@Table(name = "races")
@org.hibernate.annotations.DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"matchday", "match", "track", "car", "settings", "results", "playoffMatchup", "attachments", "penaltyRevisions", "homeTeamOverride", "awayTeamOverride"})
public class Race extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotNull
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "matchday_id", nullable = false)
	private Matchday matchday;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "match_id")
	private Match match;

	@Convert(converter = UtcInstantConverter.class)
	private Instant dateTime;

	@Column(name = "calendar_event_id")
	private String calendarEventId;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "track_id")
	private Track track;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "car_id")
	private Car car;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "car_pool_entry_id")
    private SeasonCarPoolEntry carPoolEntry;

	@OneToOne(mappedBy = "race", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
	private RaceSettings settings;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "playoff_matchup_id")
	private PlayoffMatchup playoffMatchup;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "home_team_id")
	@Getter(AccessLevel.NONE)
	private Team homeTeamOverride;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "away_team_id")
	@Getter(AccessLevel.NONE)
	private Team awayTeamOverride;

	@OneToMany(mappedBy = "race", cascade = CascadeType.ALL, orphanRemoval = true)
	@org.hibernate.annotations.SQLOrder("COALESCE(NULLIF(position, 0), 99)")
	private List<RaceResult> results = new ArrayList<>();

    @OneToMany(mappedBy = "race", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("revisionNumber ASC")
    private List<RacePenaltyRevision> penaltyRevisions = new ArrayList<>();

	@OneToMany(mappedBy = "race", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("updatedAt DESC")
	private List<RaceAttachment> attachments = new ArrayList<>();

	// Convenience delegation methods — resolve teams from override, Match, or PlayoffMatchup
	public Team getHomeTeam() {
		if (homeTeamOverride != null) {
			return homeTeamOverride;
		}
		if (match != null) {
			return match.getHomeTeam();
		}
		if (playoffMatchup != null) {
			return playoffMatchup.getTeam1();
		}
		return null;
	}

	/** Puts team 2 of the playoff matchup at home when {@code reversed}; without both teams no override stays. */
	public void seatPlayoffTeams(boolean reversed) {
		boolean swap = reversed && playoffMatchup.isReady();
		homeTeamOverride = swap ? playoffMatchup.getTeam2() : null;
		awayTeamOverride = swap ? playoffMatchup.getTeam1() : null;
	}

	public Team getAwayTeam() {
		if (awayTeamOverride != null) {
			return awayTeamOverride;
		}
		if (match != null) {
			return match.getAwayTeam();
		}
		if (playoffMatchup != null) {
			return playoffMatchup.getTeam2();
		}
		return null;
	}

	/** Even legs carry overrides that reverse the teams of the match or playoff matchup. */
	public boolean hasTeamOverrides() {
		return homeTeamOverride != null || awayTeamOverride != null;
	}

	/** Short name of the away team, "Bye" without an opponent, or "TBD" while it is not yet known. */
	public String awayLabel() {
		return getAwayTeam() != null ? getAwayTeam().getShortName() : isBye() ? "Bye" : "TBD";
	}

	public boolean isBye() {
		return match != null && match.isBye();
	}

	/** The pairing's score for the home team of this race. */
	public Integer getHomeScore() {
		return hasTeamOverrides() ? secondScore() : firstScore();
	}

	public Integer getAwayScore() {
		return hasTeamOverrides() ? firstScore() : secondScore();
	}

	private Integer firstScore() {
		if (match != null) {
			return match.getHomeScore();
		}
		if (playoffMatchup != null) {
			return playoffMatchup.getHomeScore();
		}
		return null;
	}

	private Integer secondScore() {
		if (match != null) {
			return match.getAwayScore();
		}
		if (playoffMatchup != null) {
			return playoffMatchup.getAwayScore();
		}
		return null;
	}

	/** The form labels of everything that setup graphics and the trailer still need. */
	public List<String> missingSetup() {
		var missing = new ArrayList<String>();
		if (track == null) missing.add("Track");
		if (car == null) missing.add("Car");
		var unit = matchday.getSeason().getRaceDistanceUnit();
		missing.addAll((settings == null ? new RaceSettings(this) : settings).missing(unit));
		return missing;
	}

	public boolean hasAllSettings() {
		return settings != null && settings.isComplete();
	}

	public boolean hasCalendarEvent() {
		return hasText(calendarEventId);
	}
}
