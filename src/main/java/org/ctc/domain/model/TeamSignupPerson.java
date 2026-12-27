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

@Entity
@Table(name = "team_signup_people")
@Getter
@Setter
@NoArgsConstructor
public class TeamSignupPerson extends BaseEntity {

	public static final int MAX_NAME = 64;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "signup_id", nullable = false)
	private TeamSignup signup;

	@Column(name = "sort_index", nullable = false)
	private int sortIndex;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private TeamRole role;

	@Column(nullable = false, length = MAX_NAME)
	private String name;

	@Column(name = "discord_name", length = MAX_NAME)
	private String discordName;

	@Column(name = "discord_user_id", length = 32)
	private String discordUserId;

	/** Whether the index is a place in a list that holds at most {@code limit} people. */
	public static boolean isPosition(int index, int limit) {
		return index >= 0 && index < limit;
	}

	TeamSignupPerson(TeamSignup signup, int sortIndex, TeamRole role, String name, String discordName) {
		this.signup = signup;
		this.sortIndex = sortIndex;
		this.role = role;
		this.name = name;
		this.discordName = discordName;
	}
}
