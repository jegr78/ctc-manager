package org.ctc.domain.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.exception.RecordedIncidentException;
import org.ctc.domain.incidents.PairingKey;
import org.ctc.domain.incidents.RecordedIncidentValues;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RecordedIncident;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.RecordedIncidentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Stores incidents that an admin records by hand; nothing here posts to Discord or changes a result. */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecordedIncidentService {

	private final RecordedIncidentRepository incidents;
	private final RaceRepository races;
	private final ScoreWriteLockService locks;

	/** Records an incident under the next number of the race's match. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public RecordedIncident create(UUID raceId, UUID reportingTeamId, RecordedIncidentValues values) {
		locks.lockRace(raceId);
		return store(new RecordedIncident(), race(raceId), reportingTeamId, values);
	}

	/** Changes an incident; it can move to another race of the same match. */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public RecordedIncident update(UUID id, UUID raceId, UUID reportingTeamId, RecordedIncidentValues values) {
		var incident = get(id);
		locks.lockRace(incident.getRace().getId());
		var race = racesOfPairing(incident.getRace()).stream().filter(other -> other.getId().equals(raceId)).findFirst()
				.orElseThrow(() -> new RecordedIncidentException(Map.of("raceId", "Choose a race of this match.")));
		return store(incident, race, reportingTeamId, values);
	}

	/** Stores an incident for a caller that already holds the lock of the race's season. */
	@Transactional(propagation = Propagation.MANDATORY)
	public RecordedIncident store(RecordedIncident incident, Race race, UUID reportingTeamId, RecordedIncidentValues values) {
		var team = reportingTeam(race, reportingTeamId);
		var previous = incident.getRace();
		if (previous == null || !PairingKey.of(previous).id().equals(PairingKey.of(race).id())) {
			incident.setCaseNumber(1 + incidents.findHighestNumber(racesOfPairing(race).stream().map(Race::getId).toList()));
		}
		incident.setRace(race);
		incident.setReportingTeam(team);
		incident.setLocation(values.location());
		incident.setInvolvedDrivers(values.involvedDrivers());
		incident.setDescription(values.description());
		incident.setAnalysis(values.analysis());
		incident.setDecision(values.decision());
		incident.setDecisionDate(values.decisionDate());
		incident.setEvidenceLinks(values.evidenceLinks());
		incident.setSourceUrl(values.sourceUrl());
		var stored = incidents.saveAndFlush(incident);
		log.info("Stored recorded incident {} of race {}", stored.getId(), race.getId());
		return stored;
	}

	@Transactional(readOnly = true)
	public RecordedIncident get(UUID id) {
		return incidents.findById(id).orElseThrow(() -> new EntityNotFoundException("Recorded incident", id));
	}

	/** Deletes the incident and returns the race it belonged to. */
	@Transactional
	public Race delete(UUID id) {
		var incident = get(id);
		incidents.delete(incident);
		log.info("Deleted recorded incident {} of race {}", id, incident.getRace().getId());
		return incident.getRace();
	}

	/** The races of the race's match or playoff matchup in the order that numbers them. */
	@Transactional(readOnly = true)
	public List<Race> racesOfPairing(Race race) {
		if (race.getPlayoffMatchup() != null) return TieBreakRule.ordered(races.findByPlayoffMatchupId(race.getPlayoffMatchup().getId()));
		return race.getMatch() == null ? List.of(race) : TieBreakRule.ordered(races.findByMatchId(race.getMatch().getId()));
	}

	/** Whether the race has the two teams an incident needs. */
	public static boolean isRecordable(Race race) {
		return race.getHomeTeam() != null && race.getAwayTeam() != null;
	}

	private static Team reportingTeam(Race race, UUID teamId) {
		if (!isRecordable(race)) throw new BusinessRuleException("An incident needs a race with two teams");
		if (teamId == null) return null;
		return Stream.of(race.getHomeTeam(), race.getAwayTeam()).filter(team -> team.getId().equals(teamId)).findFirst()
				.orElseThrow(() -> new RecordedIncidentException(Map.of("reportingTeamId", "Choose one of the two teams of this match.")));
	}

	private Race race(UUID raceId) {
		return races.findById(raceId).orElseThrow(() -> new EntityNotFoundException("Race", raceId));
	}
}
