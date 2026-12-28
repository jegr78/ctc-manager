package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.INCIDENT_REPORTS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reports recorded incidents whose number repeats in their match or whose reporting team does not race there; it names IDs only. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RecordedIncidentAuditService {

    private final RecordedIncidentRepository incidents;

    public List<DataAuditFinding> inspect() {
        var findings = new ArrayList<DataAuditFinding>();
        var numbers = new HashSet<String>();
        var rows = incidents.findAllForBackup().stream()
                .sorted(Comparator.comparing(RecordedIncident::getCreatedAt).thenComparing(RecordedIncident::getId)).toList();
        for (var incident : rows) {
            var race = incident.getRace();
            if (!numbers.add(PairingKey.of(race).id() + ":" + incident.getCaseNumber())) {
                findings.add(finding(incident.getId(), "Another recorded incident of the match has the same number.",
                        "Record it again and delete this one; the new one takes the next number."));
            }
            var team = incident.getReportingTeam();
            if (team != null && Stream.of(race.getHomeTeam(), race.getAwayTeam()).filter(Objects::nonNull).noneMatch(own -> own.getId().equals(team.getId()))) {
                findings.add(finding(incident.getId(), "The reporting team does not race in this match.", "Open the incident and choose the reporting team again."));
            }
        }
        return findings;
    }

    private static DataAuditFinding finding(UUID id, String evidence, String correction) {
        return new DataAuditFinding(INCIDENT_REPORTS, AMBIGUOUS, "Recorded incident " + id, evidence, correction);
    }
}
