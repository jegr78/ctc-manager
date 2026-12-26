package org.ctc.domain.model;

import jakarta.persistence.*;
import org.ctc.domain.service.StoredFileCleanup;
import jakarta.validation.constraints.NotBlank;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@org.hibernate.annotations.DynamicUpdate
@EntityListeners(StoredFileCleanup.class)
@Table(name = "matchdays")
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"phase", "group", "matches", "races"})
public class Matchday extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "phase_id", nullable = false)
	private SeasonPhase phase;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "group_id")
	private SeasonPhaseGroup group;

	@NotBlank
	@Column(nullable = false)
	private String label;

	@Column(nullable = false)
	private int sortIndex;

	@Column(name = "pick_deadline")
	private LocalDateTime pickDeadline;

    @Column(name = "picks_open", nullable = false)
    private boolean picksOpen;

    @Column(name = "pick_window_version", nullable = false)
    private long pickWindowVersion;

	@Column(name = "scheduled_weekend", length = 64)
	private String scheduledWeekend;

	// Refresh children explicitly before refreshing the aggregate during a locked deletion.
	@OneToMany(mappedBy = "matchday", cascade = {CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REMOVE, CascadeType.DETACH}, orphanRemoval = true)
	private List<Match> matches = new ArrayList<>();

	@OneToMany(mappedBy = "matchday", cascade = {CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REMOVE, CascadeType.DETACH}, orphanRemoval = true)
	private List<Race> races = new ArrayList<>();

	public Matchday(SeasonPhase phase, String label, int sortIndex) {
		this.phase = phase;
		this.label = label;
		this.sortIndex = sortIndex;
	}

	/**
	 * Convenience getter — derives season via {@code getPhase().getSeason()}.
	 */
	public Season getSeason() {
		return phase != null ? phase.getSeason() : null;
	}

	/** The label, followed by the group unless the label names it as whole words; "D" is part of every "MD 1". */
	public String getLabelWithGroup() {
		return labelWithGroup(group == null ? null : group.getName());
	}

	/** Like {@link #getLabelWithGroup()} for the group of a pairing on a matchday that all groups share. */
	public String labelWithGroup(String groupName) {
		if (groupName == null || Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(groupName) + "(?![\\p{L}\\p{N}])",
				Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(label).find()) return label;
		return label + " · " + groupName;
	}

	/** Whether another matchday has the same sort order in this phase and, for matchdays of one group, in that group. */
	public boolean sharesSortOrderWith(Matchday other) {
		// Only getters load a Hibernate proxy; its fields stay empty.
		var otherGroup = other.getGroup();
		return sortIndex == other.getSortIndex() && phase.getId().equals(other.getPhase().getId())
				&& Objects.equals(group == null ? null : group.getId(), otherGroup == null ? null : otherGroup.getId());
	}
}
