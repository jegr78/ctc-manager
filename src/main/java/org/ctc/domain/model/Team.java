package org.ctc.domain.model;

import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "teams")
@org.hibernate.annotations.DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"seasonDrivers", "parentTeam", "subTeams"})
public class Team extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@NotBlank
	@Column(nullable = false)
	private String name;

	@NotBlank
	@Column(nullable = false)
	private String shortName;

	private String logoUrl;

	private String primaryColor;

	private String secondaryColor;

	private String accentColor;

	@Column(length = 32)
	private String discordRoleId;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "parent_team_id")
	private Team parentTeam;

	@OneToMany(mappedBy = "parentTeam")
	@OrderBy("shortName ASC")
	private List<Team> subTeams = new ArrayList<>();

	@OneToMany(mappedBy = "team")
	private List<SeasonDriver> seasonDrivers = new ArrayList<>();

	public Team(String name, String shortName) {
		this.name = name;
		this.shortName = shortName;
	}

	public Team(String name, String shortName, Team parentTeam) {
		this.name = name;
		this.shortName = shortName;
		this.parentTeam = parentTeam;
	}

	public boolean isSubTeam() {
		return parentTeam != null;
	}

	public boolean hasSubTeams() {
		return subTeams != null && !subTeams.isEmpty();
	}

	/** Only one level: a sub-team has no sub-teams of its own. */
	public boolean canBeParent() {
		return !isSubTeam();
	}

	public Team getParentOrSelf() {
		return parentTeam != null ? parentTeam : this;
	}

	/** Takes the logo and each color that this sub-team lacks from its parent. Returns whether something changed. */
	public boolean inheritMissingLook() {
		if (!lacksLookOfParent()) return false;
		if (logoUrl == null) logoUrl = parentTeam.getLogoUrl();
		if (primaryColor == null) primaryColor = parentTeam.getPrimaryColor();
		if (secondaryColor == null) secondaryColor = parentTeam.getSecondaryColor();
		if (accentColor == null) accentColor = parentTeam.getAccentColor();
		return true;
	}

	/** Whether the parent has a logo or a color that this sub-team lacks. */
	public boolean lacksLookOfParent() {
		return parentTeam != null && (logoUrl == null && parentTeam.getLogoUrl() != null
				|| primaryColor == null && parentTeam.getPrimaryColor() != null
				|| secondaryColor == null && parentTeam.getSecondaryColor() != null
				|| accentColor == null && parentTeam.getAccentColor() != null);
	}

	public String getEffectiveDiscordRoleId() {
		if (hasText(discordRoleId)) {
			return discordRoleId;
		}
		if (parentTeam != null) {
			String parentId = parentTeam.getDiscordRoleId();
			if (hasText(parentId)) {
				return parentId;
			}
		}
		return null;
	}

}
