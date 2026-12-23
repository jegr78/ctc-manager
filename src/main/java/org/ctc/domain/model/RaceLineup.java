package org.ctc.domain.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "race_lineups")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"race", "driver", "team"})
public class RaceLineup extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotNull
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "race_id", nullable = false)
	private Race race;

	@NotNull
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "driver_id", nullable = false)
	private Driver driver;

	@NotNull
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "team_id", nullable = false)
	private Team team;

	@Column(name = "is_guest", nullable = false)
	private boolean guest;

	/** The alternative PSN ID the driver used in this match; null follows his current one. */
	@Column(name = "psn_id")
	private String psnId;

	public RaceLineup(Race race, Driver driver, Team team) {
		this.race = race;
		this.driver = driver;
		this.team = team;
	}

	public RaceLineup(Race race, Driver driver, Team team, boolean guest) {
		this.race = race;
		this.driver = driver;
		this.team = team;
		this.guest = guest;
	}

	/** The PSN ID to show for this start. */
	public String shownPsnId() {
		return psnId != null ? psnId : driver.getPsnId();
	}

	/** The nickname, or the shown PSN ID for a driver whose nickname is missing or only repeats his PSN ID. */
	public String shownNickname() {
		var nickname = driver.getNickname();
		return nickname == null || nickname.isBlank() || nickname.equals(driver.getPsnId()) ? shownPsnId() : nickname;
	}
}
