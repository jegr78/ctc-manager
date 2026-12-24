package org.ctc.domain.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.springframework.util.StringUtils.hasText;

import jakarta.persistence.*;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "race_settings")
@Getter
@Setter
@NoArgsConstructor
public class RaceSettings extends BaseEntity {

    @Enumerated(EnumType.STRING)
    @Column(name = "start_type", nullable = false, length = 24)
    private RaceStartType startType = RaceStartType.GRID_FALSE_START;

    @Enumerated(EnumType.STRING)
    @Column(name = "slipstream", nullable = false, length = 16)
    private RaceSlipstream slipstream = RaceSlipstream.REAL;

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "race_id", nullable = false, unique = true)
	private Race race;

	private Integer numberOfLaps;
	private Integer tyreWearMultiplier;
	private Integer fuelConsumptionMultiplier;
	private Integer refuelingSpeed;
	private String initialFuel;
	private Integer numberOfRequiredPitStops;
	@Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TimeProgressionMode timeProgressionMode = TimeProgressionMode.MULTIPLIER;
    private Integer timeProgressionMultiplier;


	private String weather;
	private String timeOfDay;
	private String availableTyres;
	private String mandatoryTyres;

	public RaceSettings(Race race) {
		this.race = race;
	}

    public String getTimeProgressionDisplay() {
        if (timeProgressionMode == TimeProgressionMode.EQUAL_CONDITIONS) return "Equal Conditions";
        return timeProgressionMultiplier == null ? "Not set" : timeProgressionMultiplier + "x";
    }

    public boolean isTimeProgressionComplete() {
        return timeProgressionMode == TimeProgressionMode.EQUAL_CONDITIONS
                ? timeProgressionMultiplier == null
                : timeProgressionMode == TimeProgressionMode.MULTIPLIER
                    && timeProgressionMultiplier != null && timeProgressionMultiplier >= 0;
    }

	public boolean isComplete() {
		return missing().isEmpty();
	}

	/** The form labels of the settings without a value. */
	public List<String> missing() {
		return missing(RaceDistanceUnit.LAPS);
	}

	public List<String> missing(RaceDistanceUnit distance) {
		var values = new LinkedHashMap<String, Boolean>();
		values.put("Start Type", startType != null);
		values.put("Race Slipstream", slipstream != null);
		values.put(distance.getFieldLabel(), numberOfLaps != null);
		values.put("Required Pit Stops", numberOfRequiredPitStops != null);
		values.put("Tyre Wear Multiplier", tyreWearMultiplier != null);
		values.put("Fuel Consumption Multiplier", fuelConsumptionMultiplier != null);
		values.put("Initial Fuel", hasText(initialFuel));
		values.put("Refueling Speed", refuelingSpeed != null);
		values.put("Time of Day", hasText(timeOfDay));
		values.put("Time Progression", isTimeProgressionComplete());
		values.put("Weather", hasText(weather));
		values.put("Available Tyres", hasText(availableTyres));
		values.put("Mandatory Tyres", hasText(mandatoryTyres));
		return values.entrySet().stream().filter(value -> !value.getValue()).map(Map.Entry::getKey).toList();
	}
}
