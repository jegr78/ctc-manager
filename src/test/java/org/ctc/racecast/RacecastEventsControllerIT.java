package org.ctc.racecast;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.ctc.TestHelper;
import org.ctc.domain.repository.RaceRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastEventsControllerIT {

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired RaceRepository races;

    @Test
    void givenPairingStartingTomorrow_whenListingEvents_thenAnswerItsRefTitleAndStartInTheContractShape() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcListWeb");
        var start = Instant.now().plus(Duration.ofDays(1)).truncatedTo(ChronoUnit.SECONDS);
        fixture.race().setDateTime(start);
        races.save(fixture.race());
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();

        // when / then
        mvc.perform(get("/racecast/v1/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.v").value(1))
                .andExpect(jsonPath("$.events[?(@.ref == '%s')].title".formatted(ref))
                        .value(hasItem("Test_RcListWeb MD1 · Test_RcListWeb_HOM vs Test_RcListWeb_AWY")))
                .andExpect(jsonPath("$.events[?(@.ref == '%s')].starts_at".formatted(ref)).value(hasItem(start.toString())));
    }
}
