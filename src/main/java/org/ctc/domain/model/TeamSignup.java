package org.ctc.domain.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.service.StoredFileCleanup;

/** A team's request to take part in a season. */
@Entity
@EntityListeners(StoredFileCleanup.class)
@Table(name = "team_signups")
@Getter
@Setter
@NoArgsConstructor
public class TeamSignup extends BaseEntity implements StoredFileRow {

	public static final int MAX_NAME = 100;
	public static final int MAX_SHORT_NAME = 10;
	public static final int MAX_REASON = 500;
	public static final int MAX_PEOPLE = 200;
	public static final int MAX_LOGO_URL = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "season_id", nullable = false)
	private Season season;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private SignupStatus status = SignupStatus.OPEN;

	@Column(nullable = false, length = MAX_NAME)
	private String name;

	@Column(name = "short_name", nullable = false, length = MAX_SHORT_NAME)
	private String shortName;

	@Column(name = "primary_color", length = 7)
	private String primaryColor;

	@Column(name = "secondary_color", length = 7)
	private String secondaryColor;

	@Column(name = "accent_color", length = 7)
	private String accentColor;

	@Column(name = "logo_url", length = MAX_LOGO_URL)
	private String logoUrl;

	@Convert(converter = UtcInstantConverter.class)
	@Column(name = "submitted_at", nullable = false)
	private Instant submittedAt;

	@Convert(converter = UtcInstantConverter.class)
	@Column(name = "decided_at")
	private Instant decidedAt;

	@Column(name = "internal_reason", length = MAX_REASON)
	private String internalReason;

	/** The season entry an approval led to; empty again when that team left the season. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "season_team_id")
	private SeasonTeam seasonTeam;

	@OneToMany(mappedBy = "signup", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("sortIndex ASC")
	private List<TeamSignupPerson> people = new ArrayList<>();

	public void addPerson(TeamRole role, String name, String discordName) {
		people.add(new TeamSignupPerson(this, people.size(), role, name, discordName));
	}

	/** The logo, or null when the signup has none. */
	@Override
	public String storedFilePath() {
		return logoUrl;
	}

	/** Whether the URL names a file directly inside the upload folder of the signup. */
	public static boolean isOwnLogo(UUID id, String url) {
		String folder = "/uploads/signups/" + id + "/";
		if (url == null || url.length() > MAX_LOGO_URL || !url.startsWith(folder)) return false;
		String file = url.substring(folder.length());
		return !file.isEmpty() && !file.equals(".") && !file.equals("..") && file.indexOf('/') < 0 && file.indexOf('\\') < 0;
	}
}
