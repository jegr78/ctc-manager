package org.ctc.admin.service;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.springframework.stereotype.Service;

/**
 * Renders the share kit graphics. Only a landscape download of a kind racecast lists goes through
 * {@link BroadcastGraphicService}, which keeps it; previews and portraits are never kept.
 */
@Service
@RequiredArgsConstructor
public class SocialGraphicService {

    private final BroadcastGraphicService broadcastGraphics;
    private final MatchdayPairingsGraphicService pairings;
    private final MatchdayResultsGraphicService matchdayResults;
    private final MatchResultsGraphicService matchResults;
    private final StandingsGraphicService standings;
    private final PowerRankingsGraphicService powerRankings;
    private final SeasonPhaseRepository phases;

    /** Rendered files and the name their download carries. */
    public record SocialFiles(String name, List<byte[]> files) {
    }

    public enum SocialFormat {
        LANDSCAPE(""), PORTRAIT("-4x5");

        private final String fileSuffix;

        SocialFormat(String fileSuffix) {
            this.fileSuffix = fileSuffix;
        }

        public String fileSuffix() {
            return fileSuffix;
        }

        public static Optional<SocialFormat> parse(String value) {
            for (var format : values()) {
                if (format.name().equals(value == null ? "" : value.toUpperCase(Locale.ROOT))) return Optional.of(format);
            }
            return Optional.empty();
        }
    }

    /** Only the matches of the group when one is given; that graphic is never kept for a broadcast. */
    public byte[] matchdayPairings(Matchday matchday, UUID groupId, SocialFormat format, boolean preview) throws IOException {
        if (groupId != null) {
            return format == SocialFormat.PORTRAIT ? pairings.generatePairingsPortrait(matchday, groupId) : pairings.generatePairings(matchday, groupId);
        }
        if (format == SocialFormat.PORTRAIT) return pairings.generatePairingsPortrait(matchday);
        return preview ? pairings.generatePairings(matchday) : broadcastGraphics.matchdayPairings(matchday);
    }

    public byte[] matchdayResults(Matchday matchday, UUID groupId, SocialFormat format) throws IOException {
        if (groupId != null) {
            return format == SocialFormat.PORTRAIT ? matchdayResults.generateResultsPortrait(matchday, groupId) : matchdayResults.generateResults(matchday, groupId);
        }
        return format == SocialFormat.PORTRAIT ? matchdayResults.generateResultsPortrait(matchday) : matchdayResults.generateResults(matchday);
    }

    public byte[] matchResults(Match match, SocialFormat format) throws IOException {
        return format == SocialFormat.PORTRAIT ? matchResults.generateMatchResultsPortrait(match) : matchResults.generateMatchResults(match);
    }

    public SocialFiles standings(UUID phaseId, SocialFormat format, boolean preview) throws IOException {
        var phase = phases.findById(phaseId).orElseThrow(() -> new EntityNotFoundException("SeasonPhase", phaseId));
        var season = phase.getSeason();
        return new SocialFiles(season.getDisplayLabel() + " standings" + format.fileSuffix(), standings(season, phase, format, preview));
    }

    /** The phase's combined table: one 16:9 image, or portraits of at most ten rows each. */
    public List<byte[]> standings(Season season, SeasonPhase phase, SocialFormat format, boolean preview) throws IOException {
        if (format == SocialFormat.PORTRAIT) return standings.generateStandingsPortraits(season, phase);
        return List.of(preview ? standings.generateCombinedStandings(season, phase) : broadcastGraphics.combinedStandings(season, phase));
    }

    /** The rankings in the given order: one 16:9 image, or portraits of at most ten rows each. */
    public List<byte[]> powerRankings(int year, int number, String subtitle, List<UUID> teamIds, SocialFormat format,
                                      boolean preview) throws IOException {
        if (format == SocialFormat.PORTRAIT) return powerRankings.generateRankingsPortraits(year, number, subtitle, teamIds);
        return List.of(preview ? powerRankings.generateRankings(year, number, subtitle, teamIds)
                : broadcastGraphics.powerRankings(year, number, subtitle, teamIds));
    }
}
