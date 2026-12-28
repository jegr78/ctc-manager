package org.ctc.admin.service;

import static org.ctc.admin.dto.DataAuditFinding.Category.PAIRING;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.AMBIGUOUS;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.RECONSTRUCTIBLE;
import static org.ctc.admin.dto.DataAuditFinding.Resolution.UNDETERMINABLE;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.dto.DataAuditFinding;
import org.ctc.domain.model.PickState;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.IncidentMatchContextRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PickLifecycleGuard;
import org.ctc.domain.service.PlayoffHomeSides;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reports playoff races whose home team is inconsistent or gives one team two home races more than the other. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PlayoffHomeAuditService {

	private final RaceRepository races;
	private final MatchdayPickRepository picks;
	private final IncidentMatchContextRepository incidentContexts;
	private final PickLifecycleGuard pickGuard;

	public List<DataAuditFinding> inspect(List<PlayoffMatchup> matchups) {
		var findings = new ArrayList<DataAuditFinding>();
		for (var matchup : matchups) {
			var legs = races.findByPlayoffMatchupId(matchup.getId());
			var wrong = legs.stream().filter(race -> race.getMatch() == null && race.hasTeamOverrides() && !swapsTeams(race, matchup)).toList();
			wrong.forEach(race -> findings.add(new DataAuditFinding(PAIRING, AMBIGUOUS, describe(race),
					"Race orientation %s vs %s, the playoff matchup is %s vs %s".formatted(name(race.getHomeTeam()), name(race.getAwayTeam()),
							name(matchup.getTeam1()), name(matchup.getTeam2())),
					"Decide the race's orientation; an overridden race names the matchup teams swapped")));
			boolean imported = legs.stream().anyMatch(race -> race.getMatch() != null);
			if (wrong.isEmpty() && !imported && matchup.isReady() && legs.size() >= matchup.getRound().getBestOfLegs()) {
				unevenHomeRaces(matchup, legs).ifPresent(findings::add);
			}
		}
		return findings;
	}

	private Optional<DataAuditFinding> unevenHomeRaces(PlayoffMatchup matchup, List<Race> legs) {
		int reversed = (int) legs.stream().filter(Race::hasTeamOverrides).count();
		int regular = legs.size() - reversed;
		if (Math.abs(regular - reversed) < 2) return Optional.empty();
		boolean tooManyForTeam1 = regular > reversed;
		var favoured = tooManyForTeam1 ? matchup.getTeam1() : matchup.getTeam2();
		var other = tooManyForTeam1 ? matchup.getTeam2() : matchup.getTeam1();
		var planned = PlayoffHomeSides.reversedInTurn(legs);
		var candidates = legs.stream().filter(race -> race.hasTeamOverrides() != tooManyForTeam1).toList();
		var race = candidates.stream().filter(leg -> planned.contains(leg.getId()) == tooManyForTeam1).findFirst().orElse(candidates.getLast());
		boolean recorded = !races.findIdsWithRecordedTeams(Set.of(race.getId())).isEmpty();
		boolean replaceable = !recorded && race.getResults().isEmpty() && !matchup.isSettled() && legs.size() == matchup.getRound().getBestOfLegs()
				&& !pickGuard.protects(race) && incidentContexts.findByPlayoffMatchupId(matchup.getId()).isEmpty();
		return Optional.of(new DataAuditFinding(PAIRING, replaceable ? RECONSTRUCTIBLE : UNDETERMINABLE, describe(race),
				"%s is at home in %d races and %s in %d. %s".formatted(name(favoured), Math.max(regular, reversed), name(other),
						Math.min(regular, reversed), cause(race, recorded, favoured, other)),
				replaceable ? "Delete %s and add it again, then %s is at home in it".formatted(label(race), name(other))
						: "Keep the race as it is; swapping home and away turns every race of the matchup"));
	}

	private String cause(Race race, boolean recorded, Team favoured, Team other) {
		if (recorded) return "A pick, publication, incident report, penalty or DSQ of %s names %s as its home team".formatted(label(race), name(favoured));
		var season = race.getMatchday().getSeason().getId();
		if (picks.findBySeasonId(season).stream().anyMatch(pick -> pick.getState() != PickState.APPROVED && pick.getTeam().getId().equals(other.getId()))) {
			return "A pending pick of %s may reserve the track or car of %s".formatted(name(other), label(race));
		}
		var entry = race.getCarPoolEntry();
		if (entry != null && races.findByMatchdaySeasonId(season).stream().anyMatch(used -> used.getCarPoolEntry() != null && used.getHomeTeam() != null
				&& used.getCarPoolEntry().getId().equals(entry.getId()) && used.getHomeTeam().getId().equals(other.getId()))) {
			return "%s already used the pool entry %s of %s at home".formatted(name(other), entry.getLabel(), label(race));
		}
		return "No record explains the side of " + label(race);
	}

	private static boolean swapsTeams(Race race, PlayoffMatchup matchup) {
		return matchup.isReady() && race.getHomeTeam() != null && race.getAwayTeam() != null
				&& race.getHomeTeam().getId().equals(matchup.getTeam2().getId()) && race.getAwayTeam().getId().equals(matchup.getTeam1().getId());
	}

	private static String label(Race race) {
		var label = RaceNumbering.label(race);
		return label == null ? "the race" : label;
	}

	private static String describe(Race race) {
		return "Race %s on matchday '%s' of %s".formatted(race.getId(), race.getMatchday().getLabel(), race.getMatchday().getSeason().getName());
	}

	private static String name(Team team) {
		return team == null ? "no team" : team.getShortName();
	}
}
