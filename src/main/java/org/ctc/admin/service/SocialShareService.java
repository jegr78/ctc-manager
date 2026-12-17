package org.ctc.admin.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.SocialCaptionService.Pairing;
import org.ctc.admin.service.SocialCaptionService.SocialCaptions;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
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
                published(season) ? links.matchday(season.getDisplayLabel(), matchday.getLabel()) : null));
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
