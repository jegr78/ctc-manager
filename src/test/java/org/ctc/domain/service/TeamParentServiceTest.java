package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.util.Optional;
import java.util.UUID;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.exception.TeamParentException;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.TeamRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TeamParentServiceTest {

    @Mock private TeamRepository teams;
    @Mock private ScoreWriteLockService locks;
    @Mock private EntityManager entityManager;
    @InjectMocks private TeamParentService service;

    private final Team team = new Team("Test Red", "T-RED");

    @BeforeEach
    void storeTeam() {
        team.setId(UUID.randomUUID());
        lenient().when(teams.findById(team.getId())).thenReturn(Optional.of(team));
    }

    @ParameterizedTest
    @ValueSource(classes = {LockTimeoutException.class, PessimisticLockException.class})
    void givenTeamLockedElsewhere_whenChangingTheParent_thenTheRefusalBelongsToTheField(Class<? extends RuntimeException> failure) {
        // given
        doThrow(failure).when(entityManager).refresh(eq(team), any(LockModeType.class));

        // when / then
        assertThatThrownBy(() -> service.change(team.getId(), null, UUID.randomUUID(), false, null)).isInstanceOf(TeamParentException.class)
                .hasMessage("The team or one of its seasons is being saved elsewhere. Try again.");
        assertThatThrownBy(() -> service.requireParent(team.getId())).isInstanceOf(TeamParentException.class);
    }

    @Test
    void givenSeasonLockedElsewhere_whenChangingTheParent_thenTheRefusalBelongsToTheField() {
        // given
        doThrow(new BusinessRuleException("Selections changed while saving.")).when(locks).lockAllSeasons();

        // when / then
        assertThatThrownBy(() -> service.change(team.getId(), null, null, false, null)).isInstanceOf(TeamParentException.class)
                .hasMessage("The team or one of its seasons is being saved elsewhere. Try again.");
    }
}
