package org.ctc.domain.service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.incidents.PublicRecordedIncident;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.IncidentReport;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.repository.IncidentReportRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads what the website shows of recorded incidents: decided ones, without their source. */
@Service
@RequiredArgsConstructor
public class RecordedIncidentPublicReadService {

	private final RecordedIncidentRepository incidents;
	private final IncidentReportRepository reports;

	@Transactional(readOnly = true)
	public List<PublicRecordedIncident> forSeason(UUID seasonId) {
		Objects.requireNonNull(seasonId);
		return incidents.findDecidedBySeasonId(seasonId).stream().map(this::project).toList();
	}

	/** The match of each Discord report, so that both kinds of cases share one order. */
	@Transactional(readOnly = true)
	public Map<UUID, PairingKey> matchesOfReports(Collection<UUID> reportIds) {
		return reports.findAllById(reportIds).stream()
				.collect(Collectors.toMap(IncidentReport::getId, report -> PairingKey.of(report.getRace())));
	}

	private PublicRecordedIncident project(RecordedIncident incident) {
		var race = incident.getRace();
		var matchday = race.getMatchday();
		String home = race.getHomeTeam() == null ? "TBD" : race.getHomeTeam().getShortName();
		return new PublicRecordedIncident(incident.getId(), incident.getCaseNumber(), PairingKey.of(race), matchday.getId(), matchday.getLabel(),
				matchday.getSortIndex(), home + " vs " + race.awayLabel(), RaceNumbering.label(race),
				incident.getReportingTeam() == null ? null : incident.getReportingTeam().getName(), incident.getInvolvedDrivers(),
				incident.getLocation(), incident.getDescription(), incident.getAnalysis(), incident.getDecision(), incident.getDecisionDate(),
				RecordedIncidentValues.split(incident.getEvidenceLinks()));
	}
}
