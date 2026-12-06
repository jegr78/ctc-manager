package org.ctc.racecast.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

/**
 * The latest classification racecast sent for one leg, kept until an admin confirms or discards it.
 *
 * <p>Holds the race id without a foreign key and lives outside {@code org.ctc.domain.model}, so backups leave it out.
 */
@Entity
@Table(name = "racecast_result_drafts")
@Getter
@NoArgsConstructor
@ToString(exclude = {"classification", "qualifying"})
public class RacecastResultDraft {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "race_id", nullable = false, unique = true)
    private UUID raceId;

    @Column(nullable = false, length = 80)
    private String reference;

    @Column(nullable = false)
    private int revision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RacecastDraftStatus status;

    @Column(nullable = false, columnDefinition = "LONGTEXT")
    private String classification;

    @Column(nullable = false, columnDefinition = "LONGTEXT")
    private String qualifying;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    public RacecastResultDraft(UUID raceId, String reference) {
        this.raceId = raceId;
        this.reference = reference;
    }

    /** Replaces the content with a new send and reopens the draft. */
    public void replace(String classification, String qualifying, Instant at) {
        this.classification = classification;
        this.qualifying = qualifying;
        this.receivedAt = at;
        this.revision++;
        this.status = RacecastDraftStatus.OPEN;
        this.decidedAt = null;
    }

    public void decide(RacecastDraftStatus decision, Instant at) {
        this.status = decision;
        this.decidedAt = at;
    }
}
