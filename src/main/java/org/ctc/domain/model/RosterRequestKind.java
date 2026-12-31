package org.ctc.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum RosterRequestKind {
	ADD("add"), REMOVE("remove"), RENAME("rename"), BRING_BACK("bring back");

	/** What stands before the driver when the bot names a change. */
	private final String verb;
}
