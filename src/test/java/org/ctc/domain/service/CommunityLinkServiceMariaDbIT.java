package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import org.ctc.CtcManagerApplication;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(classes = CtcManagerApplication.class)
@ActiveProfiles({"local", "dev"})
@Testcontainers
@EnabledIfSystemProperty(named = "docker.available", matches = "true")
@Tag("integration")
class CommunityLinkServiceMariaDbIT extends CommunityLinkServiceIT {
    @Container static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:11")
            .withDatabaseName("ctc_community_link_test").withUsername("ctc").withPassword("test");
    @Autowired PlatformTransactionManager transactions;

    @Test
    void givenEmptyListReadByTwoRequests_whenBothAddTheFirstLink_thenOneIsStoredAndTheOtherFailsAsAConflict() throws Exception {
        // given
        repository.deleteAllInBatch();
        var bothHaveRead = new CyclicBarrier(2);

        // when
        List<Object> answers;
        try (var threads = Executors.newFixedThreadPool(2)) {
            var requests = Stream.of("one", "two").map(name -> threads.submit(() -> {
                try {
                    return new TransactionTemplate(transactions).<Object>execute(status -> {
                        repository.findAllForUpdate();
                        await(bothHaveRead);
                        return service.save(null, name, "https://example.test/" + name).getName();
                    });
                } catch (ConcurrencyFailureException conflict) {
                    return "conflict";
                }
            })).toList();
            answers = List.of(requests.getFirst().get(), requests.getLast().get());
        }

        // then
        assertThat(answers).containsOnlyOnce("conflict");
        assertThat(repository.count()).isEqualTo(1);
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (InterruptedException | BrokenBarrierException broken) {
            throw new IllegalStateException(broken);
        }
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", database::getJdbcUrl);
        properties.add("spring.datasource.username", database::getUsername);
        properties.add("spring.datasource.password", database::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.mariadb.jdbc.Driver");
    }
}
