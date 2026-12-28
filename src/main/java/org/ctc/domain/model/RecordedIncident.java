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
import java.time.LocalDate;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

/** An incident of a race with the stewards' ruling, entered by an admin and independent of the Discord workflow. */
@Entity
@Table(name = "recorded_incidents")
@Getter
@Setter
@NoArgsConstructor
@ToString(onlyExplicitlyIncluded = true)
public class RecordedIncident extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	@ToString.Include
	private UUID id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "race_id", nullable = false)
	private Race race;

	/** Counts the recorded incidents of a match across its races. */
	@Column(name = "case_number", nullable = false)
	private int caseNumber;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "reporting_team_id")
	private Team reportingTeam;

	@Column(length = 200)
	private String location;

	/** One driver per line, as written at the time. */
	@Column(name = "involved_drivers", length = 2000)
	private String involvedDrivers;

	@Column(nullable = false, columnDefinition = "LONGTEXT")
	private String description;

	@Column(columnDefinition = "LONGTEXT")
	private String analysis;

	/** Null while the stewards have not decided. */
	@Column(columnDefinition = "LONGTEXT")
	private String decision;

	@Column(name = "decision_date")
	private LocalDate decisionDate;

	/** One link per line. */
	@Column(name = "evidence_links", length = 4000)
	private String evidenceLinks;

	/** Where the texts come from; for admins only. */
	@Column(name = "source_url", length = 500)
	private String sourceUrl;

	/** Identifies an imported incident for a later import. */
	@Column(name = "external_reference", length = 500)
	private String externalReference;

	public boolean isDecided() {
		return decision != null;
	}
}
