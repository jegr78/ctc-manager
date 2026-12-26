package org.ctc.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/** The saved team order of one stand: a matchday, a playoff round or, without either, the pre-season of the season. */
@Entity
@Table(name = "power_rankings")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"season", "matchday", "playoffRound"})
public class PowerRanking extends BaseEntity {

	public static final int MAX_SUBTITLE = 120;
	public static final int MAX_TEAM_ORDER = 4000;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "season_id", nullable = false)
	private Season season;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "matchday_id")
	private Matchday matchday;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "playoff_round_id")
	private PlayoffRound playoffRound;

	/** Null while the stand's own name is used. */
	@Column(length = MAX_SUBTITLE)
	private String subtitle;

	@Column(name = "team_order", nullable = false, length = MAX_TEAM_ORDER)
	private String teamOrder;

	public static String joined(List<UUID> teamIds) {
		return teamIds.stream().map(UUID::toString).collect(Collectors.joining(","));
	}

	public static List<UUID> parsed(String teamOrder) {
		return Arrays.stream(teamOrder.split(",")).map(UUID::fromString).toList();
	}

	/** The ID of the matchday or round, or of the season for the pre-season. */
	public UUID standId() {
		if (matchday != null) return matchday.getId();
		return playoffRound != null ? playoffRound.getId() : season.getId();
	}
}
