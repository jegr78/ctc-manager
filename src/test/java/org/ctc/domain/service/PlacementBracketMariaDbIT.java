package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.ctc.CtcManagerApplication;
import org.ctc.domain.model.PlacementMatches;
import org.ctc.domain.repository.SeasonRepository;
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
    @Autowired private SeasonRepository savedSeasons;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void givenBracket_whenItsPageIsReadOutsideAWriteTransaction_thenItOpens() {
        // given
        var season = savedSeasons.findAll().getLast();
        var playoff = playoffs.createPlayoff(season.getId(), "Test read only", 4, PlacementMatches.NONE, null, null, null, false);

        // when
        var data = playoffs.getPlayoffDetailData(playoff.getId());

        // then
        assertThat(data.bracketSize().locked()).isFalse();
        assertThat(playoffs.getPlayoffListData(season.getId()).bracketSize().numberOfTeams()).isEqualTo(4);
    }
}
