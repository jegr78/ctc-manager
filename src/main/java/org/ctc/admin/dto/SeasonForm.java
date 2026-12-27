package org.ctc.admin.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.ctc.domain.model.CarPoolMode;
import org.ctc.domain.model.SignupWindow;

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

    /** Null keeps the stored signup settings. */
    private Boolean signupOpen;

    private LocalDateTime signupClosesAt;

    private CarPoolMode carPoolMode = CarPoolMode.FIXED_CARS;

    /** The closing time as an instant; the form field holds UTC wall-clock time. */
    public Instant signupClosesInstant() {
        return signupClosesAt == null ? null : signupClosesAt.toInstant(ZoneOffset.UTC);
    }

    public void signupClosesInstant(Instant closesAt) {
        signupClosesAt = closesAt == null ? null : LocalDateTime.ofInstant(closesAt, ZoneOffset.UTC);
    }

    public SignupWindow signupWindow() {
        return signupOpen == null ? null : new SignupWindow(signupOpen, signupClosesInstant());
    }
}
