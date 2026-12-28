package org.ctc.domain.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "playoff_matchups")
@org.hibernate.annotations.DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"round", "team1", "team2", "winner", "walkoverTeam", "nextMatchup", "loserNextMatchup", "races"})
public class PlayoffMatchup extends BaseEntity {

    @Column(name = "pick_deadline_override")
    private java.time.LocalDateTime pickDeadlineOverride;

    @Column(name = "pick_window_version", nullable = false)
    private long pickWindowVersion;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotNull
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "round_id", nullable = false)
	private PlayoffRound round;

	@Column(name = "bracket_position", nullable = false)
	private int bracketPosition;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "team1_id")
	private Team team1;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "team2_id")
	private Team team2;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "winner_id")
	private Team winner;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "next_matchup_id")
	private PlayoffMatchup nextMatchup;

	/** The placement matchup the beaten team moves on to. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "loser_next_matchup_id")
	private PlayoffMatchup loserNextMatchup;

	private Integer homeScore;

	private Integer awayScore;

	@Column(nullable = false)
	private boolean bye;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "walkover_team_id")
	private Team walkoverTeam;

	@Column(name = "decided_by_tie_break", nullable = false)
	private boolean decidedByTieBreak;

	/** A placement match that was never held; both teams share its better place. */
	@Column(name = "not_played", nullable = false)
	private boolean notPlayed;

	/** Whether team 2 is at home in race 1, as an admin decided it by hand; null leaves the side to the seeds. */
	@Column(name = "manual_team2_home")
	private Boolean manualTeam2Home;

	@Column(name = "stream_link", length = 500)
	private String streamLink;

	@Column(name = "streamer", length = 100)
	private String streamer;

	@Column(name = "decision_reason", length = 500)
	private String decisionReason;

	@Column(name = "decision_history", columnDefinition = "LONGTEXT")
	private String decisionHistory;

	@OneToMany(mappedBy = "playoffMatchup")
	@OrderBy("dateTime ASC NULLS LAST")
	private List<Race> races = new ArrayList<>();

	public PlayoffMatchup(PlayoffRound round, int bracketPosition) {
		this.round = round;
		this.bracketPosition = bracketPosition;
	}

	public boolean isComplete() {
		return winner != null;
	}

	/** Whether nothing more is expected here: the matchup has a winner or was not played. */
	public boolean isSettled() {
		return isComplete() || notPlayed;
	}

	/** The beaten team of a decided matchup; null while undecided and after a bye. */
	public Team getLoser() {
		if (winner == null || bye) {
			return null;
		}
		return team1 != null && team1.getId().equals(winner.getId()) ? team2 : team1;
	}

	/** Whether the teams of this matchup move on to the first slot of the next one. */
	public boolean feedsFirstSlot() {
		return bracketPosition % 2 == 0;
	}

	public boolean hasBroadcast() {
		return streamLink != null || streamer != null;
	}

	public Team getSlot(boolean first) {
		return first ? team1 : team2;
	}

	public void setSlot(boolean first, Team team) {
		if (first) {
			team1 = team;
		} else {
			team2 = team;
		}
	}

	public boolean isReady() {
		return team1 != null && team2 != null;
	}

	/** The slot team whose points a driver of this team scores: the team itself, else its parent; null for any other team. */
	public Team slotOf(Team team) {
		for (var candidate : java.util.Arrays.asList(team, team.getParentTeam())) {
			if (candidate == null) continue;
			if (team1 != null && team1.getId().equals(candidate.getId())) return team1;
			if (team2 != null && team2.getId().equals(candidate.getId())) return team2;
		}
		return null;
	}

	/** Whether the team plays for the second slot; an imported race can name a sub-team of its slot. */
	public boolean isFromSecondSlot(Team team) {
		if (team == null || team2 == null || team1 != null && team1.getId().equals(team.getId())) return false;
		return team2.getId().equals(team.getId()) || team2.getParentOrSelf().getId().equals(team.getParentOrSelf().getId());
	}

    public Integer getOfficialHomeScore() {
        if (walkoverTeam == null) return homeScore;
        return WalkoverScoring.score(team1, team2, walkoverTeam, round.getPlayoff().getPhase().getRaceScoring()).home();
    }

    public Integer getOfficialAwayScore() {
        if (walkoverTeam == null) return awayScore;
        return WalkoverScoring.score(team1, team2, walkoverTeam, round.getPlayoff().getPhase().getRaceScoring()).away();
    }
}
