package org.ctc.racecast;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TieBreakRule;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.racecast.api.EventInfo;
import org.ctc.racecast.api.EventList;
import org.ctc.racecast.api.Widget;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves a racecast reference to its pairing and describes the pairing's legs as racecast races. */
@Service
@RequiredArgsConstructor
public class RacecastEventService {

    static final int EVENT_TITLE_MAX = 80;
    static final int RACE_TITLE_MAX = 60;
    static final int GRAPHIC_NAME_MAX = 40;
    static final Duration LIST_PAST = Duration.ofHours(24);
    static final Duration LIST_AHEAD = Duration.ofDays(14);
    static final int LIST_MAX = 50;

    private final MatchRepository matches;
    private final PlayoffMatchupRepository matchups;
    private final RaceRepository races;
    private final Clock clock;
    private final FileStorageService storage;
    private final RacecastGraphicsService graphics;

    /** A broadcastable pairing: its legs in tie-break leg order, never empty. */
    public record Side(UUID id, String shortName) { }

    public record Pairing(RacecastReference reference, String title, Side first, Side second, List<Race> legs) {
        public Pairing {
            legs = List.copyOf(legs);
        }
    }

    @Transactional(readOnly = true)
    public Optional<EventInfo> event(String ref) {
        return pairing(ref).map(pairing -> new EventInfo(1, pairing.title(),
                IntStream.range(0, pairing.legs().size())
                        .mapToObj(index -> eventRace(index, pairing.legs().get(index)))
                        .toList(),
                List.of(new Widget(RacecastLiveService.LIVE_SCORE, RacecastLiveService.LIVE_SCORE_TITLE, "score",
                        RacecastLiveService.sample(pairing)))));
    }

    @Transactional(readOnly = true)
    public EventList events() {
        return events(clock.instant());
    }

    /** The pairings whose first leg starts from 24 hours before {@code now} to 14 days after, by start, at most 50. */
    @Transactional(readOnly = true)
    public EventList events(Instant now) {
        var from = now.minus(LIST_PAST);
        var to = now.plus(LIST_AHEAD);
        var references = new LinkedHashSet<RacecastReference>();
        for (var race : races.findByDateTimeBetween(from, to)) {
            // A CSV playoff import also links its legs to a Match; the playoff matchup is the pairing.
            if (race.getPlayoffMatchup() != null) references.add(RacecastReference.playoff(race.getPlayoffMatchup().getId()));
            else if (race.getMatch() != null) references.add(RacecastReference.match(race.getMatch().getId()));
        }
        return new EventList(1, references.stream()
                .map(this::pairing)
                .flatMap(Optional::stream)
                .map(pairing -> new Listed(pairing, pairing.legs().getFirst().getDateTime()))
                .filter(listed -> listed.start() != null && !listed.start().isBefore(from) && !listed.start().isAfter(to))
                .sorted(Comparator.comparing(Listed::start).thenComparing(listed -> listed.pairing().reference().value()))
                .limit(LIST_MAX)
                .map(listed -> new EventList.Event(listed.pairing().reference().value(), listed.pairing().title(),
                        listed.start().toString()))
                .toList());
    }

    private record Listed(Pairing pairing, Instant start) { }

    /** The generated HUD overlay graphic of a race, when there is one. */
    public Optional<Path> overlay(UUID raceId) {
        var file = storage.resolve(overlayUpload(raceId));
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    public static String overlayUrl(UUID raceId) {
        return "/racecast/v1/overlay/" + raceId + ".png";
    }

    private static String overlayUpload(UUID raceId) {
        return "/uploads/races/" + raceId + "/overlay.png";
    }

    public static String graphicUrl(UUID raceId, RacecastGraphics graphic) {
        return "/racecast/v1/graphics/" + raceId + "/" + graphic.slug() + ".png";
    }

    public static String infoGraphicUrl(UUID raceId, String slug) {
        return "/racecast/v1/graphics/" + raceId + "/" + RacecastGraphicsService.INFO_PREFIX + slug + ".png";
    }

    private EventInfo.EventRace eventRace(int index, Race leg) {
        var entries = new java.util.ArrayList<EventInfo.EventGraphic>();
        graphics.available(leg).forEach(graphic ->
                entries.add(new EventInfo.EventGraphic(graphic.displayName(), graphicUrl(leg.getId(), graphic))));
        graphics.streamInfoGraphics(leg).forEach(graphic -> entries.add(new EventInfo.EventGraphic(
                RacecastText.limit(graphic.title(), GRAPHIC_NAME_MAX), infoGraphicUrl(leg.getId(), graphic.getSlug()))));
        var race = new EventInfo.EventRace(leg.getId().toString(), legTitle(index, leg)).withGraphics(entries);
        return overlay(leg.getId()).isPresent() ? race.withOverlayUrl(overlayUrl(leg.getId())) : race;
    }

    @Transactional(readOnly = true)
    public Optional<Pairing> pairing(String ref) {
        return RacecastReference.parse(ref).flatMap(this::pairing);
    }

    private Optional<Pairing> pairing(RacecastReference reference) {
        return switch (reference.kind()) {
            case MATCH -> matches.findById(reference.id()).flatMap(match -> pairing(reference, match));
            case PLAYOFF -> matchups.findById(reference.id()).flatMap(matchup -> pairing(reference, matchup));
        };
    }

    /** The match's pairing reference; a match whose legs a playoff matchup also holds resolves to that playoff. */
    @Transactional(readOnly = true)
    public Optional<String> referenceForMatch(UUID matchId) {
        var reference = RacecastReference.match(matchId);
        return matches.findById(matchId).flatMap(match -> {
            var playoff = match.getRaces().stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst();
            if (playoff.isPresent()) return referenceForPlayoffMatchup(playoff.get().getId());
            return pairing(reference, match).map(pairing -> reference.value());
        });
    }

    @Transactional(readOnly = true)
    public Optional<String> referenceForPlayoffMatchup(UUID matchupId) {
        var reference = RacecastReference.playoff(matchupId);
        return matchups.findById(matchupId).flatMap(matchup -> pairing(reference, matchup)).map(pairing -> reference.value());
    }

    private static Optional<Pairing> pairing(RacecastReference reference, Match match) {
        if (match.isBye() || match.getWalkoverTeam() != null || match.getAwayTeam() == null) return Optional.empty();
        return pairing(reference, match.getMatchday().getLabel(), match.getHomeTeam(), match.getAwayTeam(), match.getRaces());
    }

    private static Optional<Pairing> pairing(RacecastReference reference, PlayoffMatchup matchup) {
        if (!matchup.isReady() || matchup.getWalkoverTeam() != null) return Optional.empty();
        boolean team2First = startsWithTeam2(matchup);
        return pairing(reference, matchup.getRound().getLabel(), team2First ? matchup.getTeam2() : matchup.getTeam1(),
                team2First ? matchup.getTeam1() : matchup.getTeam2(), matchup.getRaces());
    }

    /** The home team of race 1 comes first, like on the graphics; an imported race can name a sub-team of its slot. */
    private static boolean startsWithTeam2(PlayoffMatchup matchup) {
        if (matchup.getRaces().isEmpty()) return false;
        var home = TieBreakRule.ordered(matchup.getRaces()).getFirst().getHomeTeam();
        if (home == null || home.getId().equals(matchup.getTeam1().getId())) return false;
        return home.getId().equals(matchup.getTeam2().getId())
                || home.getParentOrSelf().getId().equals(matchup.getTeam2().getParentOrSelf().getId());
    }

    private static Optional<Pairing> pairing(RacecastReference reference, String stage, Team first, Team second, List<Race> legs) {
        if (legs.isEmpty()) return Optional.empty();
        var title = RacecastText.limit(stage + " · " + first.getShortName() + " vs " + second.getShortName(), EVENT_TITLE_MAX);
        return Optional.of(new Pairing(reference, title, new Side(first.getId(), first.getShortName()),
                new Side(second.getId(), second.getShortName()), legs.stream().sorted(TieBreakRule.LEG_ORDER).toList()));
    }

    private static String legTitle(int index, Race leg) {
        String number = RaceNumbering.label(leg, index + 1);
        return RacecastText.limit((number == null ? "" : number + ": ") + leg.getHomeTeam().getShortName() + " vs "
                + leg.getAwayTeam().getShortName(), RACE_TITLE_MAX);
    }
}
