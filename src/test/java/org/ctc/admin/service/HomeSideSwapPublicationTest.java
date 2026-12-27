package org.ctc.admin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PickPublicationAttempt;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.ctc.domain.repository.PlayoffMatchupRepository;
import org.ctc.domain.repository.PlayoffSeedRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.service.PlayoffCarSelectionService;
import org.ctc.domain.service.RaceCarSelectionService;
import org.ctc.domain.service.RaceTrackSelectionService;
import org.ctc.domain.service.ScoreWriteLockService;
import org.ctc.live.LiveEntryService;
import org.ctc.live.LiveTelemetryMemory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HomeSideSwapPublicationTest {

	@Mock private MatchRepository matches;
	@Mock private PlayoffMatchupRepository matchups;
	@Mock private PlayoffSeedRepository seeds;
	@Mock private RaceRepository races;
	@Mock private MatchdayPickRepository picks;
	@Mock private PickPublicationAttemptRepository publications;
	@Mock private ScoreWriteLockService scoreLocks;
	@Mock private PlayoffCarSelectionService playoffSelections;
	@Mock private RaceCarSelectionService carSelections;
	@Mock private RaceTrackSelectionService trackSelections;
	@Mock private LiveEntryService liveEntries;
	@Mock private LiveTelemetryMemory telemetry;
	@Mock private java.time.Clock clock;
	@InjectMocks private HomeSideSwapService swaps;

	@Test
	void givenAnUnconfirmedSettingsPost_whenSwapped_thenRefusedAndTheSidesStay() {
		// given
		var home = new Team("Test Home", "HOM");
		var phase = org.ctc.domain.service.PhaseTestFixtures.regularPhase(new Season("Test"), null, null);
		var match = new Match(new Matchday(phase, "Test MD", 1), home, new Team("Test Away", "AWY"));
		match.setId(UUID.randomUUID());
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(match.getMatchday());
		race.setMatch(match);
		when(matches.findById(match.getId())).thenReturn(Optional.of(match));
		when(races.findByMatchId(match.getId())).thenReturn(List.of(race));
		lenient().when(picks.findByRaceId(any())).thenReturn(Optional.empty());
		when(publications.findByActiveRaceId(race.getId())).thenReturn(Optional.of(mock(PickPublicationAttempt.class)));
		lenient().when(clock.instant()).thenReturn(java.time.Instant.EPOCH);

		// when / then
		assertThatThrownBy(() -> swaps.swapMatch(match.getId())).isInstanceOf(BusinessRuleException.class)
				.hasMessage("A Discord post with the settings of the race is not confirmed yet. Resolve it under Unconfirmed publications first");
		assertThat(match.getHomeTeam()).isEqualTo(home);
		verifyNoInteractions(carSelections, trackSelections);
	}
}
