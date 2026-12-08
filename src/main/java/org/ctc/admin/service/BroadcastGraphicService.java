package org.ctc.admin.service;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.admin.service.BroadcastGraphicStore.Kind;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlayoffRound;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.springframework.stereotype.Service;

/** Renders the pre-match graphics a broadcast shows and keeps each one for the racecast league service. */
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

    public byte[] matchdayPairings(Matchday matchday) throws IOException {
        var png = pairings.generatePairings(matchday);
        store.storeMatchday(matchday.getId(), Kind.MATCHUPS, png);
        return png;
    }

    public byte[] matchdaySchedule(Matchday matchday) throws IOException {
        var png = matchdaySchedule.generateSchedule(matchday);
        store.storeMatchday(matchday.getId(), Kind.SCHEDULE, png);
        return png;
    }

    public byte[] roundOverview(PlayoffRound round) throws IOException {
        var png = roundOverview.generateOverview(round);
        store.storeRound(round.getId(), Kind.MATCHUPS, png);
        return png;
    }

    public byte[] roundSchedule(PlayoffRound round) throws IOException {
        var png = roundSchedule.generateSchedule(round);
        store.storeRound(round.getId(), Kind.SCHEDULE, png);
        return png;
    }

    public byte[] powerRankings(int year, int number, String subtitle, List<UUID> teamIds) throws IOException {
        var png = powerRankings.generateRankings(year, number, subtitle, teamIds);
        store.storePowerRankings(year, number, png);
        return png;
    }

    /** Renders a phase's standings; for the regular season it also keeps one table of every team. */
    public List<byte[]> standings(Season season, SeasonPhase phase) throws IOException {
        var pngs = standings.generateStandingsBytes(season, phase);
        if (phase.getPhaseType() == PhaseType.REGULAR) {
            var combined = phase.getLayout() == PhaseLayout.GROUPS
                    ? standings.generateCombinedStandings(season, phase)
                    : pngs.getFirst();
            store.storeStandings(season.getId(), combined);
        }
        return pngs;
    }
}
