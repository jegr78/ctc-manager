package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.ctc.CtcManagerApplication;
import org.ctc.TestHelper;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.PlacementMatches;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MariaDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = CtcManagerApplication.class)
@AutoConfigureMockMvc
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
    @Autowired private SeasonManagementService seasonManagement;
    @Autowired private PlayoffSeedingService seeding;
    @Autowired private MockMvc mockMvc;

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

    @ParameterizedTest
    @CsvSource({"PLAYOFF, 1", "PLACEMENT, 9"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void givenKnockoutMatchup_whenItsBroadcastIsSavedOutsideAWriteTransaction_thenItIsStored(PhaseType type, int bestPlace) {
        // given
        var matchupId = matchup(type, bestPlace);

        // when
        boolean accepted = playoffs.acceptsStreamLink(matchupId, "https://example.test/final");
        playoffs.updateBroadcast(matchupId, "https://example.test/final", "Test streamer");

        // then
        assertThat(accepted).isTrue();
        assertThat(playoffs.acceptsStreamLink(matchupId, "no address")).isFalse();
        assertThat(playoffs.getMatchupDetail(matchupId).matchup().getStreamLink()).isEqualTo("https://example.test/final");
    }

    @ParameterizedTest
    @CsvSource({"PLAYOFF, 1", "PLACEMENT, 9"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void givenKnockoutMatchup_whenItsBroadcastIsSavedOnItsPage_thenThePageShowsIt(PhaseType type, int bestPlace) throws Exception {
        // given
        var matchupId = matchup(type, bestPlace);
        String address = "/admin/playoffs/matchup/" + matchupId;
        mockMvc.perform(get(address)).andExpect(status().isOk());

        // when
        mockMvc.perform(post(address + "/broadcast").with(csrf()).param("streamLink", "https://example.test/page").param("streamer", "Test streamer"))
                .andExpect(redirectedUrl(address));

        // then
        mockMvc.perform(get(address)).andExpect(status().isOk()).andExpect(content().string(containsString("https://example.test/page")));
        mockMvc.perform(post(address + "/broadcast").with(csrf()).param("streamLink", "no address"))
                .andExpect(status().isOk()).andExpect(content().string(containsString("not a valid web address")));
    }

    private UUID matchup(PhaseType type, int bestPlace) {
        String id = UUID.randomUUID().toString().substring(0, 8);
        var season = seasons.createSeason("Test_Broadcast_" + id);
        var first = seasons.createTeam("Test Broadcast A " + id, "T-BA" + id);
        var second = seasons.createTeam("Test Broadcast B " + id, "T-BB" + id);
        seasonManagement.addTeamToSeason(season.getId(), first.getId());
        seasonManagement.addTeamToSeason(season.getId(), second.getId());
        var bracket = playoffs.createBracket(season.getId(), new PlayoffService.BracketSetup(type, "Test bracket " + id, 2, bestPlace,
                PlacementMatches.NONE, 1, null, null, null, null, null, null, false));
        var matchupId = bracket.getRounds().getFirst().getMatchups().getFirst().getId();
        seeding.saveSeed(bracket.getId(), List.of(new PlayoffSeedingService.SeedEntry(matchupId, 1, first.getId(), 1),
                new PlayoffSeedingService.SeedEntry(matchupId, 2, second.getId(), 2)));
        playoffs.addRaceToMatchup(matchupId, null, null, null);
        return matchupId;
    }
}
