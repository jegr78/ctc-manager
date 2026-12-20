package org.ctc.sitegen.calendar;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.PlayoffRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.sitegen.SiteSlugger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Maps races with a stored Google Calendar event ID to the generated pages that show them. */
@Component
@RequiredArgsConstructor
public class CalendarRaceLinks {

    private static final String UID_SUFFIX = "@google.com";

    private final RaceRepository raceRepository;
    private final PlayoffRepository playoffRepository;
    private final SiteSlugger siteSlugger;

    /** Links for races of {@code generatedSeasons}; hrefs are relative to the site root. */
    @Transactional(readOnly = true)
    public List<RaceLink> resolve(Collection<Season> generatedSeasons) {
        Set<UUID> generated = generatedSeasons.stream().map(Season::getId).collect(Collectors.toSet());
        List<RaceLink> links = new ArrayList<>();
        for (Race race : raceRepository.findByCalendarEventIdIsNotNull()) {
            String eventId = race.getCalendarEventId().strip();
            if (eventId.isEmpty() || race.getDateTime() == null) {
                continue;
            }
            String href = href(race, generated);
            if (href != null) {
                links.add(new RaceLink(eventId + UID_SUFFIX, href, race.getDateTime()));
            }
        }
        return links;
    }

    private String href(Race race, Set<UUID> generated) {
        if (race.getPlayoffMatchup() != null) {
            var round = race.getPlayoffMatchup().getRound();
            Season season = round.getPlayoff().getPhase().getSeason();
            if (!generated.contains(season.getId()) || playoffRepository.findBySeasonId(season.getId()).isEmpty()) {
                return null;
            }
            return "season/" + siteSlugger.slugify(season.getDisplayLabel()) + "/playoff.html#round-" + round.getRoundIndex();
        }
        if (race.getMatchday() == null) {
            return null;
        }
        Season season = race.getMatchday().getPhase().getSeason();
        if (!generated.contains(season.getId())) {
            return null;
        }
        return "season/" + siteSlugger.slugify(season.getDisplayLabel()) + "/matchday/"
                + siteSlugger.matchdayFile(race.getMatchday());
    }
}
