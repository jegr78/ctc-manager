package org.ctc.live;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.live.LiveScoreService.Board;
import org.ctc.live.LiveScoreService.LegView;
import org.ctc.racecast.RacecastReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The public board of a pairing, cached per pairing for two seconds so many viewers cost one read. */
@Service
public class PublicBoardService {

    static final Duration TTL = Duration.ofSeconds(2);
    private static final Pattern HEX_COLOR = Pattern.compile("#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})");

    private final LiveScoreService live;
    private final TeamRepository teams;
    private final SeasonTeamRepository seasonTeams;
    private final Clock clock;
    private final TransactionTemplate readOnly;
    private final ConcurrentHashMap<RacecastReference, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Instant at, Optional<PublicBoard> board) { }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The collaborators are shared Spring singletons by design.")
    public PublicBoardService(LiveScoreService live, TeamRepository teams, SeasonTeamRepository seasonTeams, Clock clock,
                              PlatformTransactionManager transactions) {
        this.live = live;
        this.teams = teams;
        this.seasonTeams = seasonTeams;
        this.clock = clock;
        this.readOnly = new TransactionTemplate(transactions);
        this.readOnly.setReadOnly(true);
    }

    public Optional<PublicBoard> board(RacecastReference reference) {
        var now = clock.instant();
        cache.values().removeIf(entry -> expired(entry, now));
        return cache.compute(reference, (key, current) -> current != null && !expired(current, now)
                ? current : new Cached(now, build(key))).board();
    }

    private static boolean expired(Cached entry, Instant now) {
        return !now.isBefore(entry.at().plus(TTL));
    }

    private Optional<PublicBoard> build(RacecastReference reference) {
        return Objects.requireNonNull(readOnly.execute(status -> live.board(reference).map(this::toPublic)));
    }

    private PublicBoard toPublic(Board board) {
        var colors = new HashMap<UUID, Optional<String>>();
        var first = new PublicBoard.Side(board.first().shortName(), color(board.seasonId(), board.first().id(), colors));
        var second = new PublicBoard.Side(board.second().shortName(), color(board.seasonId(), board.second().id(), colors));
        var legs = IntStream.range(0, board.legs().size()).mapToObj(index -> {
            var leg = board.legs().get(index);
            var current = leg.raceId().equals(board.currentLeg());
            return new PublicBoard.Leg(label(board, index), status(leg, board), score(leg.legPoints()), current && !leg.saved(),
                    current);
        }).toList();
        int currentIndex = IntStream.range(0, board.legs().size())
                .filter(index -> board.legs().get(index).raceId().equals(board.currentLeg())).findFirst().orElse(0);
        var currentLeg = board.legs().get(currentIndex);
        var rows = currentLeg.rows().stream()
                .map(row -> new PublicBoard.Row(row.position(), row.psnId(), row.teamShortName(),
                        color(board.seasonId(), row.teamId(), colors), row.qualiPosition(), row.fastestLap(), row.points(),
                        row.outcome()))
                .toList();
        var current = new PublicBoard.Current(label(board, currentIndex), status(currentLeg, board), score(currentLeg.legPoints()),
                !currentLeg.saved(), rows);
        return new PublicBoard(board.title(), first, second, legs, current, score(board.total()), !board.allSaved(),
                lastChange(board.legs()));
    }

    private static String label(Board board, int index) {
        return Objects.requireNonNullElse(board.raceLabel(index), "Race");
    }

    private static String status(LegView leg, Board board) {
        if (leg.saved()) return PublicBoard.FINAL;
        return leg.raceId().equals(board.currentLeg()) ? PublicBoard.LIVE : PublicBoard.UPCOMING;
    }

    private static PublicBoard.Score score(int[] points) {
        return new PublicBoard.Score(points[0], points[1]);
    }

    private String color(UUID seasonId, UUID teamId, Map<UUID, Optional<String>> colors) {
        if (teamId == null) return null;
        return colors.computeIfAbsent(teamId, id -> seasonTeams.findBySeasonIdAndTeamId(seasonId, id)
                .map(SeasonTeam::getEffectivePrimaryColor)
                .or(() -> teams.findById(id).map(Team::getPrimaryColor))
                .map(String::strip).filter(value -> HEX_COLOR.matcher(value).matches())).orElse(null);
    }

    private static String lastChange(List<LegView> legs) {
        return legs.stream()
                .flatMap(leg -> Stream.of(leg.updatedAt(), leg.telemetry() == null ? null : leg.telemetry().at()))
                .filter(Objects::nonNull).max(Instant::compareTo).map(Instant::toString).orElse(null);
    }
}
