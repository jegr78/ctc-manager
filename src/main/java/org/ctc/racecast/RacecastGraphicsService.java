package org.ctc.racecast;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.BroadcastGraphicStore;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.domain.model.InfoGraphic;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.repository.InfoGraphicRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.PowerRankingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Finds the broadcast graphics of a leg: its own, its matchday's or playoff round's, its season's and the season's stream info graphics. */
@Service
@RequiredArgsConstructor
public class RacecastGraphicsService {

    private final RaceRepository races;
    private final FileStorageService storage;
    private final BroadcastGraphicStore store;
    private final PowerRankingService powerRankings;
    private final InfoGraphicRepository infoGraphics;
    private final InfoGraphicImageService infoGraphicImages;

    public static final String INFO_PREFIX = "info-";

    public List<RacecastGraphics> available(Race race) {
        return Arrays.stream(RacecastGraphics.values()).filter(graphic -> file(race, graphic).isPresent()).toList();
    }

    /** The season's info graphics marked for the stream, in their sort order. */
    public List<InfoGraphic> streamInfoGraphics(Race race) {
        var season = season(race);
        return season == null ? List.of() : infoGraphics.findBySeasonIdAndShowInStreamTrueOrderBySortIndexAscIdAsc(season.getId());
    }

    /** The PNG of a stream info graphic of the race's season, rendered on first use. */
    @Transactional(readOnly = true)
    public Optional<Path> infoGraphicFile(UUID raceId, String slug) {
        return races.findById(raceId).stream()
                .flatMap(race -> streamInfoGraphics(race).stream())
                .filter(graphic -> graphic.getSlug().equals(slug))
                .findFirst()
                .map(this::png);
    }

    private Path png(InfoGraphic graphic) {
        try {
            return infoGraphicImages.png(graphic);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Transactional(readOnly = true)
    public Optional<Path> file(UUID raceId, RacecastGraphics graphic) {
        return races.findById(raceId).flatMap(race -> file(race, graphic));
    }

    private Optional<Path> file(Race race, RacecastGraphics graphic) {
        return switch (graphic) {
            case OVERLAY -> raceFile(race, "overlay.png");
            case LINEUPS -> raceFile(race, "lineup.png");
            case RACE_INFO -> raceFile(race, "settings.png");
            case LOBBY_SETTINGS -> raceFile(race, "lobby-settings.png");
            case MATCHUPS -> stageFile(race, Kind.MATCHUPS);
            case SCHEDULE -> stageFile(race, Kind.SCHEDULE);
            case POWER_RANKINGS -> powerRankings.standsUpTo(race).stream()
                    .flatMap(standId -> store.powerRankings(standId).stream()).findFirst();
            case STANDINGS -> Optional.ofNullable(season(race)).flatMap(season -> store.standings(season.getId()));
        };
    }

    private Optional<Path> raceFile(Race race, String name) {
        var file = storage.resolve("/uploads/races/" + race.getId() + "/" + name);
        return Files.isRegularFile(file) ? Optional.of(file) : Optional.empty();
    }

    // A playoff leg's matchday is a technical one per leg; its broadcast stage is the round.
    private Optional<Path> stageFile(Race race, Kind kind) {
        if (race.getPlayoffMatchup() != null) {
            return store.round(race.getPlayoffMatchup().getRound().getId(), kind);
        }
        return race.getMatchday() == null ? Optional.empty() : store.matchday(race.getMatchday().getId(), kind);
    }

    private static Season season(Race race) {
        return race.getMatchday() == null ? null : race.getMatchday().getSeason();
    }
}
