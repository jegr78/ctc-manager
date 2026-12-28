package org.ctc.domain.incidents;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The public part of a decided recorded incident; {@code raceLabel}, texts and date are null when there is none. */
public record PublicRecordedIncident(UUID id, int number, PairingKey match, UUID matchdayId, String matchdayLabel, int matchdayOrder,
                                     String pairing, String raceLabel, String reportingTeam, String involvedDrivers, String location,
                                     String description, String analysis, String decision, LocalDate decisionDate, List<String> evidenceLinks) {

	public PublicRecordedIncident {
		evidenceLinks = List.copyOf(evidenceLinks);
	}

	@Override
	public String toString() {
		return "PublicRecordedIncident[" + id + "]";
	}
}
