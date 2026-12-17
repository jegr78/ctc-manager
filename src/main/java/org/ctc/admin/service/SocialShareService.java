package org.ctc.admin.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.Locale;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.SocialCaptionService.Outcome;
import org.ctc.admin.service.SocialCaptionService.Pairing;
import org.ctc.admin.service.SocialCaptionService.Ranked;
import org.ctc.admin.service.SocialCaptionService.Result;
import org.ctc.admin.service.SocialCaptionService.SocialCaptions;
import org.ctc.admin.service.SocialCaptionService.Standing;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StatsSeasonService;
import org.ctc.domain.stats.StatsPeriod.StatsSeason;
import org.ctc.sitegen.SiteProfileLinks;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the social media share kit of a page: whether it applies and the proposed texts. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SocialShareService {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final DateTimeFormatter START = DateTimeFormatter.ofPattern("EEE, dd MMM. HH:mm z", Locale.ENGLISH);

    private final SocialCaptionService captions;
    private final SiteProfileLinks links;
    private final StatsSeasonService seasons;
    private final StandingsService standings;
    private final TeamRepository teams;

    /** A share kit; without anything to show it is unavailable and has no texts. */
    public record SocialShareView(boolean available, SocialCaptions captions) {
        static final SocialShareView NONE = new SocialShareView(false, null);
    }

    public SocialShareView matchdayAnnouncement(Matchday matchday) {
        var pairings = matchday.getMatches().stream()
                .filter(match -> !match.isBye())
                .sorted(Comparator.comparing(SocialShareService::firstStart, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(SocialShareService::pairing)
                .toList();
        if (pairings.isEmpty()) return SocialShareView.NONE;
        Season season = matchday.getSeason();
        return new SocialShareView(true, captions.announcement(StatsSeason.title(season), matchday.getLabel(), pairings,
                matchdayLink(matchday)));
    }

    public SocialShareView matchdayResults(Matchday matchday) {
        var results = matchday.getMatches().stream()
                .sorted(Comparator.comparing(SocialShareService::firstStart, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(SocialShareService::result)
                .filter(Objects::nonNull)
                .toList();
        if (results.isEmpty()) return SocialShareView.NONE;
        Season season = matchday.getSeason();
        return new SocialShareView(true, captions.matchdayResults(StatsSeason.title(season), matchday.getLabel(), results,
                matchdayLink(matchday)));
    }

    public SocialShareView matchResult(Match match) {
        var result = result(match);
        if (result == null) return SocialShareView.NONE;
        var matchday = match.getMatchday();
        return new SocialShareView(true, captions.matchResult(StatsSeason.title(matchday.getSeason()), matchday.getLabel(),
                result, matchdayLink(matchday)));
    }

    /** The combined table of a regular season phase; other phases have no standings post. */
    public SocialShareView standings(SeasonPhase phase) {
        if (phase == null || phase.getPhaseType() != PhaseType.REGULAR) return SocialShareView.NONE;
        var table = standings.calculateStandings(phase.getId(), null).stream()
                .map(row -> new Standing(row.getTeam().getName(), row.getTeam().getShortName(), row.getPoints(),
                        row.getWins(), row.getDraws(), row.getLosses()))
                .toList();
        if (table.isEmpty()) return SocialShareView.NONE;
        Season season = phase.getSeason();
        return new SocialShareView(true, captions.standings(StatsSeason.title(season), table,
                published(season) ? links.standings(season.getDisplayLabel()) : null));
    }

    /** The rankings in the submitted order; the website has no rankings page, so the texts carry no link. */
    public SocialShareView powerRankings(int year, String subtitle, List<UUID> teamIds) {
        Map<UUID, Team> byId = teams.findAllById(teamIds).stream().collect(Collectors.toMap(Team::getId, Function.identity()));
        var ranking = teamIds.stream().map(byId::get).filter(Objects::nonNull)
                .map(team -> new Ranked(team.getName(), team.getShortName()))
                .toList();
        if (ranking.isEmpty()) return SocialShareView.NONE;
        return new SocialShareView(true, captions.powerRankings("Power Rankings " + year, subtitle, ranking));
    }

    private String matchdayLink(Matchday matchday) {
        Season season = matchday.getSeason();
        return published(season) ? links.matchday(season.getDisplayLabel(), matchday.getLabel()) : null;
    }

    private static Result result(Match match) {
        var outcome = match.outcome();
        if (match.isBye() || outcome == null || match.getOfficialHomeScore() == null || match.getOfficialAwayScore() == null) {
            return null;
        }
        var home = match.getHomeTeam();
        var away = match.getAwayTeam();
        Outcome side = outcome.isDraw() ? Outcome.DRAW : outcome.isWinner(home) ? Outcome.HOME : Outcome.AWAY;
        return new Result(home.getName(), home.getShortName(), away.getName(), away.getShortName(),
                match.getOfficialHomeScore(), match.getOfficialAwayScore(), side, match.getWalkoverTeam() != null, outcome.tieBreak());
    }

    private boolean published(Season season) {
        return seasons.counted().stream().anyMatch(counted -> counted.getId().equals(season.getId()));
    }

    private static Pairing pairing(Match match) {
        Instant start = firstStart(match);
        return new Pairing(match.getHomeTeam().getName(), match.getHomeTeam().getShortName(),
                match.getAwayTeam().getName(), match.getAwayTeam().getShortName(),
                start == null ? null : start.atZone(LONDON).format(START));
    }

    private static Instant firstStart(Match match) {
        return match.getRaces().stream().map(Race::getDateTime).filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
    }
}
