package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.ctc.domain.exception.CommunityLinkException;
import org.ctc.domain.exception.EntityNotFoundException;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.model.CommunityLinkValues;
import org.ctc.domain.repository.CommunityLinkRepository;
import org.ctc.domain.service.CommunityLinkService.Direction;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@CtcDevSpringBootContext
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:ctc_community_links;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@Tag("integration")
class CommunityLinkServiceIT {

    @Autowired CommunityLinkService service;
    @Autowired CommunityLinkRepository repository;

    private CommunityLink first;
    private CommunityLink second;
    private CommunityLink third;

    @BeforeEach
    void storeLinks() {
        repository.deleteAllInBatch();
        first = service.save(null, "Test A", "https://example.test/a");
        second = service.save(null, "Test B", "https://example.test/b");
        third = service.save(null, "Test C", "https://example.test/c");
    }

    @AfterEach
    void cleanUp() {
        repository.deleteAllInBatch();
    }

    @Test
    void givenLinks_whenAddingAndEditing_thenANewOneComesLastAndAnEditedOneKeepsItsPlace() {
        // when
        service.save(first.getId(), "Test A2", "https://example.test/a");
        service.save(null, "Test D", "https://example.test/d");

        // then
        assertThat(names()).containsExactly("Test A2", "Test B", "Test C", "Test D");
    }

    @Test
    void givenStoredAddress_whenSavingItAgainInAnotherCase_thenRefusedAtTheAddressAndNothingChanges() {
        // when / then
        for (UUID id : new UUID[]{null, first.getId()}) {
            assertThatThrownBy(() -> service.save(id, "Test copy", " HTTPS://Example.TEST/B ")).isInstanceOfSatisfying(CommunityLinkException.class,
                    refused -> assertThat(refused.getErrors()).containsOnlyKeys("url").containsValue("\"Test B\" already has this address."));
        }
        assertThat(names()).containsExactly("Test A", "Test B", "Test C");
    }

    @Test
    void givenLinks_whenMoving_thenNeighboursSwapAndTheEndsStay() {
        // when / then
        assertThat(service.move(third.getId(), Direction.UP, 3)).isEqualTo(new CommunityLinkService.Position("Test C", 2, 3, true));
        assertThat(names()).containsExactly("Test A", "Test C", "Test B");
        assertThat(service.move(first.getId(), Direction.DOWN, 1).number()).isEqualTo(2);
        assertThat(service.move(third.getId(), Direction.UP, 1).number()).isEqualTo(1);
        assertThat(service.move(second.getId(), Direction.DOWN, 3).number()).isEqualTo(3);
        assertThat(names()).containsExactly("Test C", "Test A", "Test B");
    }

    @Test
    void givenMovedLink_whenTheSameMoveArrivesAgain_thenNothingChanges() {
        // given
        service.move(third.getId(), Direction.UP, 3);

        // when
        var answer = service.move(third.getId(), Direction.UP, 3);

        // then
        assertThat(answer).isEqualTo(new CommunityLinkService.Position("Test C", 2, 3, false));
        assertThat(names()).containsExactly("Test A", "Test C", "Test B");
    }

    @Test
    void givenHighestStoredPosition_whenAddingALink_thenThePositionsStayWithinTheLimit() {
        // given
        third.setSortIndex(CommunityLinkValues.MAX_SORT_INDEX);
        repository.saveAndFlush(third);

        // when
        service.save(null, "Test D", "https://example.test/d");

        // then
        assertThat(service.list()).extracting(CommunityLink::getSortIndex).containsExactly(0, 1, 2, 3);
        assertThat(names()).containsExactly("Test A", "Test B", "Test C", "Test D");
    }

    @Test
    void givenDeletedLink_whenChangingItAgain_thenItIsNotFoundAndTheOthersStay() {
        // when
        service.delete(second.getId());

        // then
        assertThatThrownBy(() -> service.delete(second.getId())).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.move(second.getId(), Direction.UP, 2)).isInstanceOf(EntityNotFoundException.class);
        assertThatThrownBy(() -> service.save(second.getId(), "Test", "https://example.test/new")).isInstanceOf(EntityNotFoundException.class);
        assertThat(names()).containsExactly("Test A", "Test C");
    }

    @Test
    void givenTwoRequestsAtOnce_whenAddingTheSameAddress_thenOneIsStoredAndTheOtherRefused() throws Exception {
        // given
        var start = new CyclicBarrier(2);
        Callable<String> add = () -> {
            start.await();
            try {
                return service.save(null, "Test twice", "https://example.test/twice").getName();
            } catch (CommunityLinkException refused) {
                return "refused " + refused.getErrors().keySet();
            }
        };

        // when
        List<String> answers;
        try (var threads = Executors.newFixedThreadPool(2)) {
            var one = threads.submit(add);
            var two = threads.submit(add);
            answers = List.of(one.get(), two.get());
        }

        // then
        assertThat(answers).containsExactlyInAnyOrder("Test twice", "refused [url]");
        assertThat(names()).containsExactly("Test A", "Test B", "Test C", "Test twice");
    }

    private List<String> names() {
        return service.list().stream().map(CommunityLink::getName).toList();
    }
}
