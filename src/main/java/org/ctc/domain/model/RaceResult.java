package org.ctc.domain.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Entity
@Table(name = "race_results",
		uniqueConstraints = @UniqueConstraint(columnNames = {"race_id", "driver_id"}))
@Getter
@Setter
@NoArgsConstructor
@ToString(exclude = {"race", "driver", "disqualificationRevisions"})
public class RaceResult extends BaseEntity {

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

	/** 0 for a driver who did not start. */
	@Min(0)
	@Max(12)
	@Column(nullable = false)
	private int position;

	@Min(0)
	@Max(12)
	@Column(nullable = false)
	private int qualiPosition;

	@Column(nullable = false)
	private boolean fastestLap;

    @Column(nullable = false)
    private boolean disqualified;

    /** Never {@code DSQ}, which {@link #disqualified} records; read {@link #shownOutcome()} for both. */
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private RaceOutcome outcome = RaceOutcome.FINISHED;

    /** A retirement that does not score its position; a disconnect usually does. */
    @Column(nullable = false)
    private boolean dnfWithoutPoints;

    /** A disqualified driver who keeps his place and its race points. */
    @Column(nullable = false)
    private boolean dsqKeepsPoints;

    @OneToMany(mappedBy = "result")
    @OrderBy("revisionNumber ASC")
    private java.util.List<RaceDisqualificationRevision> disqualificationRevisions = new java.util.ArrayList<>();

    @Transient
    public int getClassificationPosition() { return RaceClassification.position(this); }

    @Transient
    public String getClassificationLabel() {
        return shownOutcome() == RaceOutcome.FINISHED ? Integer.toString(getClassificationPosition()) : shownOutcome().name();
    }

    /** The label for running text, such as P5 or DNF. */
    @Transient
    public String getPositionLabel() { return (shownOutcome() == RaceOutcome.FINISHED ? "P" : "") + getClassificationLabel(); }

    @Transient
    public String getQualiLabel() { return qualiPosition > 0 ? Integer.toString(qualiPosition) : "–"; }

    public RaceOutcome shownOutcome() { return disqualified ? RaceOutcome.DSQ : outcome; }

    public boolean scoresRacePoints() {
        return disqualified ? dsqKeepsPoints : outcome.isPlaced() && !dnfWithoutPoints;
    }

	@Column(nullable = false)
	private int pointsRace;

	@Column(nullable = false)
	private int pointsQuali;

	@Column(nullable = false)
	private int pointsFl;

	@Column(nullable = false)
	private int pointsTotal;

	public RaceResult(Race race, Driver driver, int position, int qualiPosition, boolean fastestLap) {
		this.race = race;
		this.driver = driver;
		this.position = position;
		this.qualiPosition = qualiPosition;
		this.fastestLap = fastestLap;
	}
}
