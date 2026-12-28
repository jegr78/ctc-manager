package org.ctc.admin.dto;

import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.LobbyRulesProfile;
import org.ctc.domain.model.RaceStartType;
import org.ctc.domain.model.RaceSlipstream;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class RaceForm {

	private UUID id;
	@NotNull(message = "Choose a matchday.")
	private UUID matchdayId;
	@NotNull(message = "Choose a home team.")
	private UUID homeTeamId;
	private UUID awayTeamId;
	/** The home team when the form was opened, so that a swap in the meantime is not undone. */
	private UUID loadedHomeTeamId;
	private UUID trackId;
	private UUID carId;
    private UUID carPoolEntryId;
	private LocalDateTime dateTime;
	private List<RaceResultForm> results = new ArrayList<>();

    @NotNull(message = "Reload the race form to capture the season rules.")
    private LobbyRulesProfile lobbyRulesProfile;

    /** The unit the form asked for. Null comes from a request that names none. */
    private org.ctc.domain.model.RaceDistanceUnit distanceUnit;
    @NotNull(message = "Choose a start type from the season options.")
    private RaceStartType startType;
    @NotNull(message = "Choose a race slipstream from the season options.")
    private RaceSlipstream slipstream;

	// Race Settings
	private Integer numberOfLaps;
	private Integer tyreWearMultiplier;
	private Integer fuelConsumptionMultiplier;
	private Integer refuelingSpeed;
	@Size(max = 100, message = "Use at most {max} characters.")
	private String initialFuel;
	private Integer numberOfRequiredPitStops = 0;
	private TimeProgressionMode timeProgressionMode = TimeProgressionMode.MULTIPLIER;
    private Integer timeProgressionMultiplier;
	@Size(max = 255, message = "Use at most {max} characters.")
	private String weather;
	@Size(max = 255, message = "Use at most {max} characters.")
	private String timeOfDay;
    @Size(max = 255) private String availableTyres;
    @Size(max = 255) private String mandatoryTyres;

	/** The start as an instant; the form field holds UTC wall-clock time. */
	public Instant startInstant() {
		return dateTime == null ? null : dateTime.toInstant(ZoneOffset.UTC);
	}

	public void startInstant(Instant start) {
		dateTime = start == null ? null : LocalDateTime.ofInstant(start, ZoneOffset.UTC);
	}

    /** An empty field means that no pit stop is required. */
    public void setNumberOfRequiredPitStops(Integer stops) {
        numberOfRequiredPitStops = java.util.Objects.requireNonNullElse(stops, 0);
    }
}
