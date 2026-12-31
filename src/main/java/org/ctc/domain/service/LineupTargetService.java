package org.ctc.domain.service;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.ctc.dataimport.DriverMatchingService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.lineups.LineupChoice;
import org.ctc.domain.lineups.LineupTarget;
import org.ctc.domain.lineups.LineupView;
import org.ctc.domain.model.Driver;
import org.ctc.domain.model.LineupPayload;
import org.ctc.domain.model.LineupStatus;
import org.ctc.domain.model.LineupSubmission;
import org.ctc.domain.model.LineupTargetRules;
import org.ctc.domain.model.LineupWindowEvent;
import org.ctc.domain.model.LineupWindowKind;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.picks.ChannelPickActor;
import org.ctc.domain.repository.DriverRepository;
import org.ctc.domain.repository.LineupSubmissionRepository;
import org.ctc.domain.repository.LineupSubmissionRevisionRepository;
import org.ctc.domain.repository.LineupWindowEventRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonDriverRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Lists lineup targets for a private team channel and assesses the intake window of one leg and team. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LineupTargetService {
    private static final DateTimeFormatter START = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private final PickAccessService access;
    private final SeasonRepository seasons;
    private final RaceRepository races;
    private final SeasonDriverRepository seasonDrivers;
    private final LineupSubmissionRepository submissions;
    private final LineupSubmissionRevisionRepository revisions;
    private final LineupWindowEventRepository windows;
    private final PickPublicationService publications;
    private final LineupWindowPolicy policy;
    private final DriverRepository drivers;
    private final DriverMatchingService matching;
    private final DriverOrganisationRule organisations;

    /** Open targets plus targets that already carry a submission, ordered by start time. */
    public List<LineupTarget> list(ChannelPickActor actor) {
        var current = access.authorizeChannel(actor.guildId(), actor.channelId(), actor.userId());
        var result = new LinkedHashMap<String, LineupTarget>();
        for (var binding : current.bindings()) {
            if (seasons.findById(binding.seasonId()).isEmpty()) continue;
            for (var race : races.findByMatchdaySeasonId(binding.seasonId())) {
                for (var team : participants(race)) {
                    if (!LineupTargetRules.serves(binding.teamId(), team)) continue;
                    var submission = submissions.findByRaceIdAndTeamId(race.getId(), team.getId()).orElse(null);
                    if (submission == null && !LineupTargetRules.isOpenTarget(race, team)) continue;
                    var target = target(race, team, submission);
                    if (!target.editable() && submission == null) continue;
                    result.putIfAbsent(race.getId() + ":" + team.getId(), target);
                }
            }
        }
        return result.values().stream().sorted(Comparator.comparing(LineupTarget::start, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(LineupTarget::label).thenComparing(LineupTarget::raceId)).toList();
    }

    public LineupView load(ChannelPickActor actor, UUID raceId, UUID teamId) {
        var authorized = access.authorizeLineupTarget(actor, raceId, teamId);
        var race = races.findById(authorized.raceId()).orElseThrow(LineupTargetService::unavailable);
        var team = PickAccessService.participant(race, teamId);
        var submission = submissions.findByRaceIdAndTeamId(raceId, teamId).orElse(null);
        LineupPayload current = submission == null ? null : revisions
                .findBySubmissionIdAndRevisionNumber(submission.getId(), submission.getLatestRevisionNumber())
                .map(revision -> withKnownDrivers(revision.lineup())).orElse(null);
        return new LineupView(target(race, team, submission), race.getMatchday().getSeason().getLineupSize(), current,
                submission != null && submission.status() == LineupStatus.APPLIED, choices(race, team));
    }

    /** Replaces a proposal by its driver once one with that PSN ID exists. */
    private LineupPayload withKnownDrivers(LineupPayload lineup) {
        var byName = matching.findExactDrivers(lineup.proposed().stream().map(LineupPayload.Entry::psnId).toList());
        if (byName.isEmpty()) return lineup;
        var used = new HashSet<>(lineup.driverIds());
        return new LineupPayload(lineup.requiredSize(), lineup.entries().stream().map(entry -> {
            var driver = entry.proposed() ? byName.get(entry.psnId()) : null;
            return driver != null && used.add(driver.getId()) ? LineupPayload.Entry.known(driver) : entry;
        }).toList());
    }

    /** Why the team may not field the driver, empty if it may. */
    public Optional<String> refusal(UUID raceId, UUID teamId, UUID driverId) {
        var race = races.findById(raceId).orElseThrow(LineupTargetService::unavailable);
        var driver = drivers.findById(driverId).orElseThrow(() -> new BusinessRuleException("This driver no longer exists"));
        try {
            organisations.require(race.getMatchday().getSeason(), driver, PickAccessService.participant(race, teamId), raceId);
            return Optional.empty();
        } catch (BusinessRuleException refused) {
            return Optional.of(refused.getMessage());
        }
    }

    /** The following leg of the same pairing when the team plays it and may still submit for it. */
    public Optional<LineupTarget> nextLeg(ChannelPickActor actor, UUID raceId, UUID teamId) {
        var authorized = access.authorizeLineupTarget(actor, raceId, teamId);
        var race = races.findById(authorized.raceId()).orElseThrow(LineupTargetService::unavailable);
        var legs = legs(race);
        int index = legs.indexOf(race);
        if (index < 0 || index + 1 >= legs.size()) return Optional.empty();
        var next = legs.get(index + 1);
        Team team;
        try {
            team = PickAccessService.participant(next, teamId);
        } catch (BusinessRuleException notPlaying) {
            return Optional.empty();
        }
        if (!LineupTargetRules.serves(authorized.channel().bindingTeamId(), team)) return Optional.empty();
        var target = target(next, team, submissions.findByRaceIdAndTeamId(next.getId(), teamId).orElse(null));
        return target.editable() ? Optional.of(target) : Optional.empty();
    }

    /** The current window decision for one leg and team, without access checks. */
    public LineupWindowPolicy.Decision assess(Race race, Team team) {
        var override = windows.findFirstByRaceIdOrderBySequenceNumberDesc(race.getId()).map(LineupWindowEvent::getKind).orElse(null);
        return policy.assess(context(race, team, override));
    }

    LineupWindowPolicy.Context context(Race race, Team team, LineupWindowKind override) {
        boolean valid = LineupTargetRules.isOpenTarget(race, team);
        return new LineupWindowPolicy.Context(valid, valid && override == null && publications.settingsPublished(race), override, race.getDateTime());
    }

    /**
     * The registered drivers of the organisation, of the teams that replaced the fielding one or were replaced by it, and
     * of the replacing team's organisation, and everybody in a latest lineup of one of these teams this season that is not
     * applied, unless he raced for another organisation. Missing are drivers who left the roster, a replaced or replacing
     * team of the opponent's organisation, and lineups submitted against the team, its successor, a team it
     * replaced or, by another organisation, a sister team.
     */
    public List<LineupChoice> choices(Race race, Team team) {
        var season = race.getMatchday().getSeason();
        var successors = LineupTargetRules.successorTeams(race, team).stream().map(Team::getId).toList();
        var opponents = participants(race).stream().filter(side -> !side.getId().equals(team.getId())).toList();
        Predicate<Team> own = other -> LineupTargetRules.sameOrganisation(other, team) || successors.contains(other.getId())
                || organisations.sameEntrant(season, other, team)
                && opponents.stream().noneMatch(opponent -> LineupTargetRules.sameOrganisation(opponent, other));
        var registrations = seasonDrivers.findBySeasonId(season.getId());
        var former = registrations.stream().filter(registration -> !registration.isInRoster())
                .map(registration -> registration.getDriver().getId()).collect(Collectors.toSet());
        var choices = new LinkedHashMap<String, LineupChoice>();
        registrations.stream().filter(registration -> registration.isInRoster() && own.test(registration.getTeam()))
                .map(registration -> LineupChoice.known(registration.getDriver(), registration.getTeam().getShortName()))
                .forEach(choice -> choices.put(choice.key(), choice));
        submitted(race, team, own).stream().filter(choice -> !former.contains(choice.driverId()))
                .forEach(choice -> choices.putIfAbsent(choice.key(), choice));
        return choices.values().stream().sorted(Comparator.comparing(LineupChoice::psnId, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(LineupChoice::key)).toList();
    }

    private List<LineupChoice> submitted(Race race, Team team, Predicate<Team> own) {
        var season = race.getMatchday().getSeason();
        var entries = revisions.findLatestBySeasonId(season.getId()).stream()
                .filter(revision -> own.test(revision.getSubmission().getTeam()))
                // An applied driver is registered for the same entrant, unless he was removed or moved since.
                .filter(revision -> revision.getSubmission().status() != LineupStatus.APPLIED)
                .filter(revision -> !opposing(season, revision.getSubmission(), team))
                .flatMap(revision -> revision.lineup().entries().stream()).toList();
        if (entries.isEmpty()) return List.of();
        var byName = matching.findExactDrivers(entries.stream().filter(LineupPayload.Entry::proposed).map(LineupPayload.Entry::psnId).toList());
        var known = new LinkedHashMap<UUID, Driver>();
        drivers.findAllById(entries.stream().map(LineupPayload.Entry::driverId).filter(Objects::nonNull).distinct().toList())
                .forEach(driver -> known.put(driver.getId(), driver));
        byName.values().forEach(driver -> known.putIfAbsent(driver.getId(), driver));
        var refused = organisations.refusals(race, organisations.starts(race, team, List.copyOf(known.values())));
        // The main team, because the list must not tell which sister team submitted the driver.
        String main = team.getParentOrSelf().getShortName();
        return Stream.concat(known.values().stream().filter(driver -> !refused.containsKey(driver.getId())).map(driver -> LineupChoice.known(driver, main)),
                entries.stream().filter(entry -> entry.proposed() && !byName.containsKey(entry.psnId()))
                        .map(entry -> LineupChoice.of(entry, "new driver"))).toList();
    }

    /**
     * Whether another team submitted this lineup against the team, its successor or a team it replaced, or another
     * organisation submitted it against a sister team. It must stay secret.
     */
    private static boolean opposing(Season season, LineupSubmission submission, Team team) {
        var submitter = submission.getTeam();
        if (submitter.getId().equals(team.getId())) return false;
        var active = season.activeTeam(team).getId();
        boolean foreign = !LineupTargetRules.sameOrganisation(submitter, team);
        return participants(submission.getRace()).stream().filter(side -> !side.getId().equals(submitter.getId()))
                .anyMatch(side -> season.activeTeam(side).getId().equals(active) || foreign && LineupTargetRules.sameOrganisation(side, team));
    }

    public LineupTarget target(Race race, Team team, LineupSubmission submission) {
        var decision = assess(race, team);
        var status = submission == null ? LineupStatus.MISSING : submission.status();
        var start = race.getDateTime();
        return new LineupTarget(race.getId(), team.getId(), label(race, team), status, submission == null ? 0 : submission.getVersion(),
                decision.editable(), decision.reason(), decision.deadline(), start);
    }

    /** Names matchday, fielding team, opponent, leg and start so sub-teams sharing a channel stay distinguishable. */
    public static String label(Race race, Team team) {
        boolean home = race.getHomeTeam() != null && team.getId().equals(race.getHomeTeam().getId());
        var opponent = home ? race.getAwayTeam() : race.getHomeTeam();
        var parts = new ArrayList<String>();
        parts.add(race.getMatchday().getLabel());
        parts.add(team.getShortName() + " vs " + (opponent != null ? opponent.getShortName() : race.isBye() ? "Bye" : "TBD")
                + (home ? " (home)" : " (away)"));
        var legs = legs(race);
        if (RaceNumbering.isNumbered(race)) parts.add(RaceNumbering.name(legs.indexOf(race) + 1) + "/" + RaceNumbering.count(race));
        parts.add(start(race.getDateTime()));
        return String.join(" | ", parts);
    }

    static String start(java.time.Instant start) { return start == null ? "No start time" : START.format(start.atZone(LineupWindowPolicy.ZONE)) + " Berlin"; }

    public static List<Race> legs(Race race) {
        var rows = race.getPlayoffMatchup() != null ? race.getPlayoffMatchup().getRaces()
                : race.getMatch() != null ? race.getMatch().getRaces() : List.of(race);
        return TieBreakRule.ordered(rows);
    }

    private static List<Team> participants(Race race) {
        var teams = new ArrayList<Team>();
        if (race.getHomeTeam() != null) teams.add(race.getHomeTeam());
        if (race.getAwayTeam() != null && (race.getHomeTeam() == null || !race.getAwayTeam().getId().equals(race.getHomeTeam().getId()))) teams.add(race.getAwayTeam());
        return teams;
    }

    private static BusinessRuleException unavailable() { return new BusinessRuleException("Lineup target is unavailable"); }
}
