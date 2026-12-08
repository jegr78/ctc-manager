package org.ctc.racecast;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.service.FileStorageService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
@Transactional
class RacecastOverlayControllerIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired FileStorageService storage;

    @Test
    void givenGeneratedOverlay_whenLoadingTheEvent_thenTheLegCarriesItsAbsoluteOverlayUrlAndServesThePng() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcOverlay");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();
        var raceId = fixture.race().getId();
        var file = storage.resolve("/uploads/races/" + raceId + "/overlay.png");
        Files.createDirectories(file.getParent());
        Files.write(file, PNG);

        try {
            // when / then
            mvc.perform(get("/racecast/v1/event").param("ref", ref))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.races[0].overlay_url")
                            .value("http://localhost/racecast/v1/overlay/" + raceId + ".png"));
            mvc.perform(get("/racecast/v1/overlay/{race}.png", raceId))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(PNG));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void givenNoGeneratedOverlay_whenLoadingTheEventOrTheOverlay_thenNoUrlAndNotFoundAsVersionedJson() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcNoOverlay");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", ref))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.races[0].overlay_url").doesNotExist());
        mvc.perform(get("/racecast/v1/overlay/{race}.png", fixture.race().getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.v").value(1));
        mvc.perform(get("/racecast/v1/overlay/{race}.png", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.v").value(1));
    }
}
