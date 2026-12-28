package org.ctc.sitegen;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.incidents.PublicIncidentCase;
import org.ctc.domain.incidents.PublicRecordedIncident;

/** One incident on the public page, reported through Discord or recorded by hand; what a kind does not have is null. */
public record PublicIncidentView(UUID id, PairingKey match, Integer number, UUID matchdayId, String matchdayLabel, int matchdayOrder,
                                 String pairing, String raceLabel, String reference, String reportingParty, String involvedDrivers,
                                 String placeLabel, String place, String description, String evidenceReferences, List<String> evidenceLinks,
                                 String analysis, String ruling, String version, String dateLabel, String date) {

	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

	public PublicIncidentView {
		evidenceLinks = List.copyOf(evidenceLinks);
	}

	static PublicIncidentView of(PublicIncidentCase report, PairingKey match) {
		return new PublicIncidentView(report.id(), match == null ? new PairingKey(report.id(), report.pairing()) : match, null,
				report.matchdayId(), report.matchdayLabel(), report.matchdayOrder(), report.pairing(), report.raceLabel(), report.reference(),
				report.reportingParty(), report.involvedDrivers(), "Replay timestamp", report.replayTimestamp(), report.description(),
				report.evidenceReferences(), List.of(), null, report.ruling(), "Published version " + report.rulingVersion(),
				report.getPublishedAtLabel(), report.publishedAt().toString());
	}

	static PublicIncidentView of(PublicRecordedIncident incident) {
		LocalDate date = incident.decisionDate();
		return new PublicIncidentView(incident.id(), incident.match(), incident.number(), incident.matchdayId(), incident.matchdayLabel(),
				incident.matchdayOrder(), incident.pairing(), incident.raceLabel(), "Incident " + incident.number(), incident.reportingTeam(),
				incident.involvedDrivers(), "Location", incident.location(), incident.description(), null, incident.evidenceLinks(),
				incident.analysis(), incident.decision(), date == null ? null : "Decided", date == null ? null : DATE.format(date),
				date == null ? null : date.toString());
	}

	/** Whether the report names a team, a driver or a place. */
	public boolean hasFacts() {
		return reportingParty != null || involvedDrivers != null || place != null;
	}

	@Override
	public String toString() {
		return "PublicIncidentView[" + id + "]";
	}
}
