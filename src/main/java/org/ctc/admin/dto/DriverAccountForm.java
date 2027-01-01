package org.ctc.admin.dto;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** The Discord account of a driver, with the one the page showed as stored. */
@Getter
@Setter
@NoArgsConstructor
public class DriverAccountForm {

	private String discordUserId = "";
	private String shown = "";
}
