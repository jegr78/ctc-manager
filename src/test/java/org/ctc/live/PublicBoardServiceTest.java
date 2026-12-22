package org.ctc.live;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.racecast.RacecastReference;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class PublicBoardServiceTest {

    private final LiveScoreService live = mock(LiveScoreService.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-20T20:00:00Z"));
    private final PublicBoardService boards = new PublicBoardService(live, mock(TeamRepository.class),
            mock(SeasonTeamRepository.class), clock, mock(PlatformTransactionManager.class));
    private final RacecastReference reference = RacecastReference.match(UUID.randomUUID());

    @Test
    void givenTwoReadsWithinTwoSeconds_whenReading_thenBoardIsBuiltOnce() {
        // given
        when(live.board(any())).thenReturn(Optional.empty());
        boards.board(reference);
        clock.advance(Duration.ofMillis(1999));

        // when
        boards.board(reference);

        // then
        verify(live, times(1)).board(reference);
    }

    @Test
    void givenReadAfterTwoSeconds_whenReading_thenBoardIsBuiltAgain() {
        // given
        when(live.board(any())).thenReturn(Optional.empty());
        boards.board(reference);
        clock.advance(Duration.ofSeconds(2));

        // when
        boards.board(reference);

        // then
        verify(live, times(2)).board(reference);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
