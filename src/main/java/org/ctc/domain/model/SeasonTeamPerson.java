package org.ctc.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Someone who works for a team during one season. The name is for the admin only. */
@Entity
@Table(name = "season_team_people")
@Getter
@Setter
@NoArgsConstructor
public class SeasonTeamPerson extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "season_team_id", nullable = false)
	private SeasonTeam seasonTeam;

	@Column(name = "sort_index", nullable = false)
	private int sortIndex;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private TeamRole role;

	@Column(nullable = false, length = TeamSignupPerson.MAX_NAME)
	private String name;

	@Column(name = "discord_user_id", length = 32)
	private String discordUserId;

	public SeasonTeamPerson(SeasonTeam seasonTeam) {
		this.seasonTeam = seasonTeam;
	}
}
