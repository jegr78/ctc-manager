package org.ctc.racecast;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.admin.service.InfoGraphicImageFixture;
import org.ctc.admin.service.InfoGraphicImageService;
import org.ctc.domain.model.InfoGraphicContent;
import org.ctc.domain.service.InfoGraphicService;
import org.springframework.util.FileSystemUtils;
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
class RacecastGraphicsControllerIT {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @Autowired MockMvc mvc;
    @Autowired TestHelper helper;
    @Autowired FileStorageService storage;
    @Autowired InfoGraphicService infoGraphics;
    @Autowired InfoGraphicImageService infoGraphicImages;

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

    @Test
    void givenLineupAndOverlay_whenLoadingTheEvent_thenTheLegListsBothWithAbsoluteUrlsAndServesThem() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcGraphics");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();
        var raceId = fixture.race().getId();
        var overlay = storage.resolve("/uploads/races/" + raceId + "/overlay.png");
        var lineup = storage.resolve("/uploads/races/" + raceId + "/lineup.png");
        Files.createDirectories(overlay.getParent());
        Files.write(overlay, new byte[] {1});
        Files.write(lineup, PNG);

        try {
            // when / then
            mvc.perform(get("/racecast/v1/event").param("ref", ref))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.races[0].overlay_url")
                            .value("http://localhost/racecast/v1/overlay/" + raceId + ".png"))
                    .andExpect(jsonPath("$.races[0].graphics.length()").value(2))
                    .andExpect(jsonPath("$.races[0].graphics[0].name").value("Overlay"))
                    .andExpect(jsonPath("$.races[0].graphics[0].url")
                            .value("http://localhost/racecast/v1/graphics/" + raceId + "/overlay.png"))
                    .andExpect(jsonPath("$.races[0].graphics[1].name").value("Lineups"))
                    .andExpect(jsonPath("$.races[0].graphics[1].url")
                            .value("http://localhost/racecast/v1/graphics/" + raceId + "/lineups.png"));
            mvc.perform(get("/racecast/v1/graphics/{race}/lineups.png", raceId))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(PNG));
        } finally {
            Files.deleteIfExists(overlay);
            Files.deleteIfExists(lineup);
        }
    }

    @Test
    void givenNoGraphics_whenLoadingTheEvent_thenNoGraphicsField() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcNoGraphics");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();

        // when / then
        mvc.perform(get("/racecast/v1/event").param("ref", ref))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.races[0].graphics").doesNotExist());
        mvc.perform(get("/racecast/v1/graphics/{race}/lineups.png", fixture.race().getId()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.v").value(1));
    }

    @Test
    void givenAnUnknownSlug_whenFetching_thenNotFoundAsVersionedJson() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcBadSlug");
        var raceId = fixture.race().getId();
        var lineup = storage.resolve("/uploads/races/" + raceId + "/lineup.png");
        var overlay = storage.resolve("/uploads/races/" + raceId + "/overlay.png");
        Files.createDirectories(lineup.getParent());
        Files.write(lineup, PNG);
        Files.write(overlay, PNG);

        try {
            // when / then
            for (var slug : new String[] {"Overlay", "LINEUPS", "lineup", "race_info"}) {
                mvc.perform(get("/racecast/v1/graphics/" + raceId + "/" + slug + ".png"))
                        .andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.v").value(1));
            }
            mvc.perform(get("/racecast/v1/graphics/" + raceId + "/..%2Flineups.png"))
                    .andExpect(status().isBadRequest())
                    .andExpect(content().bytes(new byte[0]));
        } finally {
            Files.deleteIfExists(lineup);
            Files.deleteIfExists(overlay);
        }
    }

    @Test
    void givenStreamAndNonStreamInfoGraphics_whenLoadingTheEvent_thenOnlyTheStreamGraphicIsListedAndServed() throws Exception {
        // given
        var fixture = helper.createFullSeasonFixture("Test_RcInfo");
        fixture.match().getRaces().add(fixture.race());
        var ref = RacecastReference.match(fixture.match().getId()).value();
        var raceId = fixture.race().getId();
        var stream = infoGraphics.create(fixture.season().getId(),
                InfoGraphicContent.of("Quick", "Facts", null, "One"), true);
        var cheatSheet = infoGraphics.create(fixture.season().getId(),
                InfoGraphicContent.of("Lobby", "Host", null, "Two"), false);
        var file = InfoGraphicImageFixture.store(infoGraphicImages, stream, PNG);

        try {
            // when / then
            mvc.perform(get("/racecast/v1/event").param("ref", ref))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.races[0].graphics.length()").value(1))
                    .andExpect(jsonPath("$.races[0].graphics[0].name").value("Quick Facts"))
                    .andExpect(jsonPath("$.races[0].graphics[0].url")
                            .value("http://localhost/racecast/v1/graphics/" + raceId + "/info-quick-facts.png"));
            mvc.perform(get("/racecast/v1/graphics/{race}/info-quick-facts.png", raceId))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(PNG));
            mvc.perform(get("/racecast/v1/graphics/{race}/info-" + cheatSheet.getSlug() + ".png", raceId))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.v").value(1));
        } finally {
            FileSystemUtils.deleteRecursively(file.getParent());
        }
    }
}
