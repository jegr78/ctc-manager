package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.ctc.domain.model.Car;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.MatchdayPick;
import org.ctc.domain.model.MatchdayPickRevision;
import org.ctc.domain.model.PickInitialFuel;
import org.ctc.domain.model.PickPayload;
import org.ctc.domain.model.PickPublicationAttempt;
import org.ctc.domain.model.PickTyre;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.Team;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.Track;
import org.ctc.domain.repository.CarRepository;
import org.ctc.domain.repository.MatchdayPickRepository;
import org.ctc.domain.repository.MatchdayPickRevisionRepository;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.ctc.domain.repository.TrackRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HomeSideChecksTest {

	@Mock private PickPublicationAttemptRepository publications;
	@Mock private MatchdayPickRepository picks;
	@Mock private MatchdayPickRevisionRepository revisions;
	@Mock private CarRepository cars;
	@Mock private TrackRepository tracks;
	@Mock private RaceCarSelectionService carSelections;
	@Mock private RaceTrackSelectionService trackSelections;
	@InjectMocks private HomeSideChecks checks;

	@Test
	void givenAnUnconfirmedSettingsPost_whenChecked_thenItIsNamedAsRunning() {
		// given
		var race = new Race();
		race.setId(UUID.randomUUID());
		when(publications.findByActiveRaceId(race.getId())).thenReturn(Optional.of(mock(PickPublicationAttempt.class)));

		// when / then
		assertThat(checks.running(race))
				.contains("A Discord post with the settings of the race is not confirmed yet. Resolve it under Unconfirmed publications first");
	}

	@Test
	void givenAReturningPickFromACategoryPool_whenItsEntryIsUsedElsewhere_thenThePickedEntryIsCheckedAndNamed() {
		// given
		var season = new Season("Test checks");
		season.setId(UUID.randomUUID());
		var day = new Matchday(PhaseTestFixtures.regularPhase(season, null, null), "Test MD", 1);
		day.setId(UUID.randomUUID());
		var home = team("HOM");
		var away = team("AWY");
		var race = new Race();
		race.setId(UUID.randomUUID());
		race.setMatchday(day);
		race.setMatch(new Match(day, home, away));
		var pick = new MatchdayPick(race, season, home);
		pick.submit();
		race.setMatch(new Match(day, away, home));
		var car = new Car("Test", "Car");
		var track = new Track("Test track");
		UUID carId = UUID.randomUUID();
		UUID trackId = UUID.randomUUID();
		car.setId(carId);
		UUID entryId = UUID.randomUUID();
		var payload = new PickPayload(trackId, carId, entryId, 12, 2, 3, 4, PickInitialFuel.DEFAULT, 1, TimeProgressionMode.MULTIPLIER, 0,
				"Test weather", "Sunset", Set.of(PickTyre.RS), Set.of());
		var revision = mock(MatchdayPickRevision.class);
		when(revision.getPayload()).thenReturn(payload);
		when(picks.findByRaceId(race.getId())).thenReturn(Optional.of(pick));
		when(revisions.findByPickIdAndRevisionNumber(pick.getId(), 1)).thenReturn(Optional.of(revision));
		when(cars.findById(carId)).thenReturn(Optional.of(car));
		when(tracks.findById(trackId)).thenReturn(Optional.of(track));
		when(carSelections.validateAssignments(eq(season.getId()), any())).thenAnswer(call -> {
			List<RaceCarSelectionService.Assignment> checked = call.getArgument(1);
			boolean picked = checked.stream().anyMatch(row -> entryId.equals(row.entryId()) && home.getId().equals(row.homeTeamId()));
			return new RaceCarSelectionService.Validation(picked ? "This home team has already used Test entry this season." : null, null, null);
		});

		// when / then
		assertThat(checks.conflict(season, List.of(race)))
				.contains("The pick of HOM for the race holds " + car.getDisplayName() + " again once HOM is at home: This home team has already used Test entry this season.");
	}

	private static Team team(String shortName) {
		var team = new Team("Test " + shortName, shortName);
		team.setId(UUID.randomUUID());
		return team;
	}
}
