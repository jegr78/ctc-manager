package org.ctc.domain.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One change to a team's roster that a team manager asked for and management decides. */
@Entity
@Table(name = "roster_requests", uniqueConstraints = @UniqueConstraint(name = "uk_roster_requests_position", columnNames = {"batch_id", "position"}))
@Getter
@Setter
@NoArgsConstructor
public class RosterRequest extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "season_id", nullable = false)
	private Season season;

	/** The main team of the organisation. */
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "team_id", nullable = false)
	private Team team;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private RosterRequestKind kind;

	/** Null for a new driver. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "driver_id")
	private Driver driver;

	/** The PSN ID of a new driver, or the new one of a renamed driver. */
	@Column(name = "psn_id", length = RosterRequestValues.MAX_PSN_ID)
	private String psnId;

	@Column(name = "display_name", length = LineupPayload.MAX_NAME)
	private String displayName;

	/** Shared by all requests of one sending. */
	@Column(name = "batch_id", nullable = false)
	private UUID batchId;

	@Column(nullable = false)
	private int position;

	@Column(name = "channel_id", nullable = false, length = 32)
	private String channelId;

	@Column(name = "submitted_by", nullable = false, length = 32)
	private String submittedBy;

	@Convert(converter = UtcInstantConverter.class)
	@Column(name = "submitted_at", nullable = false)
	private Instant submittedAt;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 16)
	private RosterRequestStatus status = RosterRequestStatus.OPEN;

	/** The admin who decided, or the Discord ID of the member who withdrew the request. */
	@Column(name = "decided_by", length = RosterRequestValues.MAX_DECIDED_BY)
	private String decidedBy;

	@Convert(converter = UtcInstantConverter.class)
	@Column(name = "decided_at")
	private Instant decidedAt;

	@Column(length = RosterRequestValues.MAX_REASON)
	private String reason;
}
