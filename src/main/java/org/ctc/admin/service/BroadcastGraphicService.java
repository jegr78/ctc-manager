package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.PowerRankingService.Sheet;
import org.springframework.stereotype.Service;

/**
 * Renders the pre-match graphics a broadcast shows and keeps the last render of each for the racecast league service.
 * Keeping a copy is best effort: a failure there never fails the download or post that rendered it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BroadcastGraphicService {

    private final MatchdayPairingsGraphicService pairings;
    private final MatchdayScheduleGraphicService matchdaySchedule;
    private final PlayoffRoundOverviewGraphicService roundOverview;
    private final PlayoffRoundScheduleGraphicService roundSchedule;
    private final PowerRankingsGraphicService powerRankings;
    private final StandingsGraphicService standings;
    private final BroadcastGraphicStore store;
    private final PowerRankingService savedRankings;

    public byte[] matchdayPairings(Matchday matchday) throws IOException {
        var png = pairings.generatePairings(matchday);
        keep("matchups", () -> store.storeMatchday(matchday.getId(), Kind.MATCHUPS, png));
        return png;
    }

    public byte[] matchdaySchedule(Matchday matchday) throws IOException {
        var png = matchdaySchedule.generateSchedule(matchday);
        keep("schedule", () -> store.storeMatchday(matchday.getId(), Kind.SCHEDULE, png));
        return png;
    }

    /** The schedule of one group; only the whole matchday is kept for a broadcast. */
    public byte[] matchdaySchedule(Matchday matchday, UUID groupId) throws IOException {
        return groupId == null ? matchdaySchedule(matchday) : matchdaySchedule.generateSchedule(matchday, groupId);
    }

    public byte[] roundOverview(PlayoffRound round) throws IOException {
        var png = roundOverview.generateOverview(round);
        keep("matchups", () -> store.storeRound(round.getId(), Kind.MATCHUPS, png));
        return png;
    }

    public byte[] roundSchedule(PlayoffRound round) throws IOException {
        var png = roundSchedule.generateSchedule(round);
        keep("schedule", () -> store.storeRound(round.getId(), Kind.SCHEDULE, png));
        return png;
    }

    public byte[] powerRankings(Sheet sheet) throws IOException {
        var png = powerRankings.generateRankings(sheet);
        keep("power rankings", () -> {
            if (savedRankings.isCurrent(sheet)) store.storePowerRankings(sheet.standId(), png);
        });
        return png;
    }

    /** Stops a broadcast from showing the graphics of an order that was changed since. */
    public void dropPowerRankings(List<UUID> standIds) {
        for (var standId : standIds) keep("power rankings", () -> store.deletePowerRankings(standId));
    }

    /** Renders a phase's standings; for the regular season it also keeps one table of every team. */
    public List<byte[]> standings(Season season, SeasonPhase phase) throws IOException {
        var pngs = standings.generateStandingsBytes(season, phase);
        if (phase.getPhaseType() == PhaseType.REGULAR) {
            keep("standings", () -> store.storeStandings(season.getId(), combined(season, phase, pngs)));
        }
        return pngs;
    }

    /** Renders one table of every team of the phase; for the regular season it is kept as the racecast standings. */
    public byte[] combinedStandings(Season season, SeasonPhase phase) throws IOException {
        var png = standings.generateCombinedStandings(season, phase);
        if (phase.getPhaseType() == PhaseType.REGULAR) {
            keep("standings", () -> store.storeStandings(season.getId(), png));
        }
        return png;
    }

    private byte[] combined(Season season, SeasonPhase phase, List<byte[]> pngs) {
        if (phase.getLayout() != PhaseLayout.GROUPS) {
            return pngs.getFirst();
        }
        try {
            return standings.generateCombinedStandings(season, phase);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void keep(String graphic, Runnable store) {
        try {
            store.run();
        } catch (RuntimeException e) {
            log.warn("Broadcast copy of the {} graphic was not kept", graphic, e);
        }
    }
}
