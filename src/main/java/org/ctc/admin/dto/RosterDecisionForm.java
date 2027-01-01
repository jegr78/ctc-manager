package org.ctc.admin.dto;

import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** The decision on one roster request, with what the page showed. */
@Getter
@Setter
@NoArgsConstructor
public class RosterDecisionForm {

	public static final String CREATE = "create";

	private String token;
	private String generation;
	/** The ID of an existing driver for a new one, {@link #CREATE}, or empty without a choice. */
	private String choice = "";
	/** The team the confirmed move names. */
	private UUID movedFrom;
	private String reason = "";
	/** The Discord account to link, blank for none. */
	private String discordUserId = "";
}
