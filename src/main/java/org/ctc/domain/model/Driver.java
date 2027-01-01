package org.ctc.domain.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(name = "drivers")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"seasonDrivers", "raceResults", "aliases", "discordUserId"})
public class Driver extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotBlank
	@Column(nullable = false, unique = true)
	private String psnId;

	@NotBlank
	@Column(nullable = false)
	private String nickname;

	@Column(nullable = false)
	private boolean active = true;

	/** Set only through {@code DriverAccountService}. */
	@Column(name = "discord_user_id", length = 32, unique = true)
	private String discordUserId;

	@Column(name = "not_on_discord", nullable = false)
	private boolean notOnDiscord;

	@OneToMany(mappedBy = "driver")
	private List<SeasonDriver> seasonDrivers = new ArrayList<>();

	@OneToMany(mappedBy = "driver")
	private List<RaceResult> raceResults = new ArrayList<>();

	@OneToMany(mappedBy = "driver", cascade = CascadeType.ALL, orphanRemoval = true)
	private List<PsnAlias> aliases = new ArrayList<>();

	public Driver(String psnId, String nickname) {
		this.psnId = psnId;
		this.nickname = nickname;
	}

	public void addAlias(String alias) {
		aliases.add(new PsnAlias(this, alias));
	}

	/** The stored spelling of the alias. */
	public Optional<String> findAlias(String name) {
		return aliases.stream().map(PsnAlias::getAlias).filter(name::equalsIgnoreCase).findFirst();
	}

	public void removeAlias(PsnAlias alias) {
		aliases.remove(alias);
	}
}
