package org.ctc.admin.dto;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** The Discord accounts chosen for the drivers of one team. */
@Getter
@Setter
@NoArgsConstructor
public class DriverAccountsForm {

	/** The choice for a driver without Discord. */
	public static final String NONE = "none";

	private UUID teamId;
	/** For each driver a Discord user ID, {@link #NONE} or blank for no decision. */
	private Map<UUID, String> accounts = new LinkedHashMap<>();
}
