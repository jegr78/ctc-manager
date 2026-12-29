package org.ctc.domain.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.MatchdayPick;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PickState;
import org.ctc.domain.model.PickTargetRules;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.picks.AuthorizedPickActor;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.picks.HomeRaceTarget;
import org.ctc.domain.picks.ManagementPickActor;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@RequiredArgsConstructor
public class PickTargetService {
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final MatchdayPickRepository picks;
    private final EntityManager entityManager;
    private final PickDeadlinePolicy deadlines;
    private final PickAccessService access;
    private final PickSessionEpoch epoch;
    private final MatchGroupService matchGroups;

    @Transactional(readOnly = true)
    public List<HomeRaceTarget> listHomeRaces(ChannelPickActor actor) {
        return homeRaces(actor, false);
    }

    @Transactional(readOnly = true)
    public HomeRaceTarget homeRace(ChannelPickActor actor, UUID raceId) {
        return homeRaces(actor, true).stream().filter(row -> raceId.equals(row.raceId())).findFirst()
                .orElseThrow(PickTargetService::unavailable);
    }

    private List<HomeRaceTarget> homeRaces(ChannelPickActor actor, boolean includeClosed) {
        if (actor == null || !snowflake(actor.guildId()) || !snowflake(actor.channelId())
                || !snowflake(actor.userId()) || actor.bindings().isEmpty()) {
            throw new BusinessRuleException("An authorized channel actor is required");
        }
        actor = access.authorizeChannel(actor.guildId(), actor.channelId(), actor.userId());
        var found = new LinkedHashMap<UUID, Found>();
        var openSeasons = new HashSet<UUID>();
        for (var binding : actor.bindings()) {
            if (binding.seasonId() == null || binding.teamId() == null) throw unavailable();
            var season = seasons.findById(binding.seasonId()).orElse(null);
            if (season == null) continue;
            var rows = races.findByMatchdaySeasonId(season.getId());
            var groups = matchGroups.raceGroupNames(rows);
            for (var race : rows) {
                if (!includeClosed && !race.getMatchday().isPicksOpen()) continue;
                if (!PickAccessService.servesHome(binding.teamId(), race)) continue;
                var pick = picks.findSnapshotByRaceId(race.getId()).orElse(null);
                if (pick != null && pick.isOfAwayTeam(race)) continue;
                if (pick != null && !pick.matchesTarget(race)) throw unavailable();
                boolean eligible = isEligible(race);
                if (!eligible && (pick == null || pick.getLatestRevisionNumber() == null)) continue;
                var state = pick == null ? PickState.MISSING : pick.getState();
                var decision = deadlines.assess(new PickDeadlinePolicy.Context(eligible, race.getMatchday().isPicksOpen(),
                        state == PickState.APPROVED, pick != null && pick.isManualClosed(), org.ctc.domain.model.MatchdayPickWindowRules.deadline(race)));
                if (race.getMatchday().isPicksOpen()) openSeasons.add(season.getId());
                found.putIfAbsent(race.getId(), new Found(season, race, rows, groups.get(race.getId()), state,
                        pick == null ? 0 : pick.getVersion(), decision));
            }
        }
        return found.values().stream().map(row -> new HomeRaceTarget(row.race().getId(),
                        teamLabel(row.season(), row.race(), row.rows(), row.groupName(), openSeasons.size() > 1),
                        row.state(), row.version(), row.decision().editable(), row.decision().reason()))
                .sorted(Comparator.comparing(HomeRaceTarget::label).thenComparing(HomeRaceTarget::raceId)).toList();
    }

    private record Found(Season season, Race race, List<Race> rows, String groupName, PickState state, long version,
                         PickDeadlinePolicy.Decision decision) { }

    public static String label(Season season, Race race, List<Race> rows, String groupName) {
        var phase = race.getMatchday().getPhase();
        var parts = new ArrayList<String>();
        parts.add(season.getDisplayLabel());
        parts.add(phase.getLabel() == null || phase.getLabel().isBlank() ? phase.getPhaseType().name() : phase.getLabel());
        return label(parts, race, rows, groupName);
    }

    /** Names the season only while the channel has open races of several, and the phase only outside the regular season. */
    private static String teamLabel(Season season, Race race, List<Race> rows, String groupName, boolean withSeason) {
        var phase = race.getMatchday().getPhase();
        var parts = new ArrayList<String>();
        if (withSeason) parts.add(season.getDisplayLabel());
        if (phase.getPhaseType() != PhaseType.REGULAR) {
            parts.add(phase.getLabel() == null || phase.getLabel().isBlank()
                    ? StringUtils.capitalize(phase.getPhaseType().name().toLowerCase(Locale.ROOT)) : phase.getLabel());
        }
        return label(parts, race, rows, groupName);
    }

    private static String label(List<String> parts, Race race, List<Race> rows, String groupName) {
        if (groupName != null) parts.add(groupName);
        parts.add(race.getMatchday().getLabel());
        parts.add(race.getHomeTeam().getShortName() + " vs " + race.awayLabel());
        var legs = rows.stream().filter(other -> Objects.equals(pairingId(other), pairingId(race))).toList();
        var number = RaceNumbering.label(race, TieBreakRule.legNumber(legs, race));
        if (number != null) parts.add(number);
        return String.join(" | ", parts);
    }

    private static UUID pairingId(Race race) {
        return race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getId() : race.getMatch() == null ? null : race.getMatch().getId();
    }

    private static boolean snowflake(String value) { return value != null && value.matches("[0-9]{1,32}"); }
    @Transactional(propagation = Propagation.MANDATORY)
    public LockedTarget lockForTeam(UUID raceId, AuthorizedPickActor actor) {
        if (actor == null || raceId == null || !raceId.equals(actor.raceId()) || actor.seasonId() == null
                || actor.teamId() == null || actor.userId() == null || !actor.userId().matches("[0-9]{1,32}")) {
            throw unavailable();
        }
        var target = locked(actor.seasonId(), raceId);
        if (target.race().getHomeTeam() == null || !actor.teamId().equals(target.race().getHomeTeam().getId())) {
            throw unavailable();
        }
        if (actor.channel() != null) {
            access.recheck(actor);
            if (!PickAccessService.servesHome(actor.channel().bindingTeamId(), target.race())) throw unavailable();
        }
        return target;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public LockedTarget lockForManagement(UUID raceId, ManagementPickActor actor) {
        if (actor == null || actor.userId() == null || actor.userId().isBlank() || actor.userId().length() > 128) {
            throw new BusinessRuleException("An authenticated management actor is required");
        }
        var race = races.findById(raceId).orElseThrow(PickTargetService::unavailable);
        var target = locked(race.getMatchday().getSeason().getId(), raceId);
        if (actor.generation() != null && !actor.generation().equals(epoch.managementGeneration())) {
            throw new BusinessRuleException("This management form was reset by a restore or application restart; reload its current version");
        }
        return target;
    }

    private LockedTarget locked(UUID seasonId, UUID raceId) {
        var season = seasons.findByIdForUpdate(seasonId).orElseThrow(PickTargetService::unavailable);
        var race = races.findBySeasonForSelectionUpdate(seasonId).stream()
                .filter(row -> raceId.equals(row.getId())).findFirst().orElseThrow(PickTargetService::unavailable);
        entityManager.refresh(race.getMatchday(), LockModeType.PESSIMISTIC_WRITE);
        entityManager.refresh(race.getMatchday().getPhase(), LockModeType.PESSIMISTIC_WRITE);
        if (!seasonId.equals(race.getMatchday().getSeason().getId())) throw unavailable();
        var pick = picks.findByRaceId(raceId).orElse(null);
        if (pick != null) {
            entityManager.refresh(pick, LockModeType.PESSIMISTIC_WRITE);
            if (!pick.matchesTarget(race)) throw unavailable();
        }
        return new LockedTarget(season, race, pick);
    }

    public boolean isEligible(Race race) {
        return PickTargetRules.isUnfinishedTarget(race);
    }

    private static BusinessRuleException unavailable() {
        return new BusinessRuleException("Pick target is unavailable");
    }
    public record LockedTarget(Season season, Race race, MatchdayPick pick) { }
}
