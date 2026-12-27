package org.ctc.admin.dto;

import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.CarPoolMode;

@Getter
@Setter
@NoArgsConstructor
public class SeasonForm {

	private UUID id;

	@NotBlank
	private String name;

	private int year;

	private int number;

	private String description;

    @org.ctc.admin.validation.SeasonDocumentUrl
    private String rulebookUrl;

    @org.ctc.admin.validation.SeasonDocumentUrl
    private String racingEtiquetteUrl;

	private boolean active;

    @jakarta.validation.constraints.Min(1)
    @jakarta.validation.constraints.Max(org.ctc.domain.model.Season.LINEUP_SIZE_MAX)
    private int lineupSize = org.ctc.domain.model.Season.LINEUP_SIZE_DEFAULT;

    /** Null keeps the stored unit. */
    private org.ctc.domain.model.RaceDistanceUnit raceDistanceUnit;

    /** Null keeps the stored limit. */
    private Boolean homeSelectionsOnce;

    private CarPoolMode carPoolMode = CarPoolMode.FIXED_CARS;
}
