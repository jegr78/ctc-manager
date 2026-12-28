package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.model.PickPublicationAttempt;
import org.ctc.domain.model.Race;
import org.ctc.domain.repository.PickPublicationAttemptRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HomeSideChecksTest {

	@Mock private PickPublicationAttemptRepository publications;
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
}
