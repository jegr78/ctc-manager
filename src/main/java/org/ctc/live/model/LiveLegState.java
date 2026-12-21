package org.ctc.live.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.ctc.live.LiveMode;

/**
 * The manually entered live positions of one leg, kept until its results are saved.
 *
 * <p>Holds the race id without a foreign key and lives outside {@code org.ctc.domain.model}, so backups leave it out.
 */
@Entity
@Table(name = "live_leg_states")
@Getter
@NoArgsConstructor
@ToString(exclude = "entries")
public class LiveLegState {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "race_id", nullable = false, unique = true)
    private UUID raceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private LiveMode mode;

    @Column(nullable = false)
    private int revision;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @OneToMany(mappedBy = "state", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<LiveLegEntry> entries = new ArrayList<>();

    public LiveLegState(UUID raceId) {
        this.raceId = raceId;
    }

    /** Sets the mode and raises the revision; the caller replaces the entries. */
    public void revise(LiveMode mode, Instant at) {
        this.mode = mode;
        this.updatedAt = at;
        this.revision++;
    }
}
