package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.model.PlacementMatches;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

@SpringBootTest(classes = CtcManagerApplication.class)
@ActiveProfiles({"local", "dev"})
@Testcontainers
@EnabledIfSystemProperty(named = "docker.available", matches = "true")
@Tag("integration")
class PlacementBracketMariaDbIT extends PlacementBracketIT {
    @Container static MariaDBContainer<?> database = new MariaDBContainer<>("mariadb:11")
            .withDatabaseName("ctc_bracket_test").withUsername("ctc").withPassword("test");
    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", database::getJdbcUrl);
        properties.add("spring.datasource.username", database::getUsername);
        properties.add("spring.datasource.password", database::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.mariadb.jdbc.Driver");
    }

    @Autowired private PlayoffService playoffs;
    @Autowired private TestHelper seasons;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void givenBracket_whenItsPageIsReadOutsideAWriteTransaction_thenItOpens() {
        // given
        var season = seasons.createSeason("Test_ReadOnly_" + UUID.randomUUID());
        var playoff = playoffs.createPlayoff(season.getId(), "Test read only", 4, PlacementMatches.NONE, null, null, null, false);

        // when
        var data = playoffs.getPlayoffDetailData(playoff.getId());

        // then
        assertThat(data.bracketSize().locked()).isFalse();
        assertThat(playoffs.getPlayoffListData(season.getId()).bracketSize().numberOfTeams()).isEqualTo(4);
    }
}
