package org.ctc.live.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Entity
@Table(name = "live_leg_entries")
@Getter
@NoArgsConstructor
@ToString(exclude = "state")
public class LiveLegEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "state_id", nullable = false)
    private LiveLegState state;

    @Column(name = "driver_id", nullable = false)
    private UUID driverId;

    @Column(name = "race_position")
    private Integer racePosition;

    @Column(name = "quali_position")
    private Integer qualiPosition;

    @Column(name = "fastest_lap", nullable = false)
    private boolean fastestLap;

    public LiveLegEntry(LiveLegState state, UUID driverId) {
        this.state = state;
        this.driverId = driverId;
    }

    public void update(Integer racePosition, Integer qualiPosition, boolean fastestLap) {
        this.racePosition = racePosition;
        this.qualiPosition = qualiPosition;
        this.fastestLap = fastestLap;
    }
}
