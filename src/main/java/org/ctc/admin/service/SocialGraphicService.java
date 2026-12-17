package org.ctc.admin.service;

import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.springframework.stereotype.Service;

/**
 * Renders the share kit graphics. Only a landscape download goes through {@link BroadcastGraphicService},
 * which keeps it for racecast; previews and portraits are never kept.
 */
@Service
@RequiredArgsConstructor
public class SocialGraphicService {

    private final BroadcastGraphicService broadcastGraphics;
    private final MatchdayPairingsGraphicService pairings;
    private final MatchdayResultsGraphicService matchdayResults;
    private final MatchResultsGraphicService matchResults;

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

    public byte[] matchdayPairings(Matchday matchday, SocialFormat format, boolean preview) throws IOException {
        if (format == SocialFormat.PORTRAIT) return pairings.generatePairingsPortrait(matchday);
        return preview ? pairings.generatePairings(matchday) : broadcastGraphics.matchdayPairings(matchday);
    }

    public byte[] matchdayResults(Matchday matchday, SocialFormat format) throws IOException {
        return format == SocialFormat.PORTRAIT ? matchdayResults.generateResultsPortrait(matchday) : matchdayResults.generateResults(matchday);
    }

    public byte[] matchResults(Match match, SocialFormat format) throws IOException {
        return format == SocialFormat.PORTRAIT ? matchResults.generateMatchResultsPortrait(match) : matchResults.generateMatchResults(match);
    }
}
