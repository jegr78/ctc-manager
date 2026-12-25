package org.ctc.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.ctc.TestHelper;
import org.ctc.domain.model.AttachmentType;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.PhaseType;
import org.ctc.domain.model.RaceAttachment;
import org.ctc.domain.model.SeasonFormat;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.repository.RaceAttachmentRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonPhaseGroupRepository;
import org.ctc.domain.repository.SeasonPhaseRepository;
import org.ctc.domain.repository.SeasonRepository;
import org.ctc.domain.repository.TeamRepository;
import org.ctc.domain.service.SeasonPhaseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Tag("integration")
class AdminDeletionIT {

    @Autowired private MockMvc mockMvc;
    @Autowired private SeasonPhaseService phaseService;
    @Autowired private SeasonPhaseRepository phases;
    @Autowired private SeasonPhaseGroupRepository groups;
    @Autowired private RaceAttachmentRepository attachments;
    @Autowired private RaceRepository races;
    @Autowired private SeasonRepository seasons;
    @Autowired private TeamRepository teams;
    @Autowired private TestHelper helper;
    @Autowired private TransactionTemplate tx;
    @Value("${app.upload-dir:uploads}") private String uploadDir;

    private TestHelper.SeasonFixture fixture;

    @AfterEach
    void cleanUp() {
        if (fixture == null) return;
        helper.deleteSeasonCascade(seasons.findById(fixture.season().getId()).orElseThrow());
        teams.deleteAll(List.of(fixture.homeTeam(), fixture.awayTeam()));
    }

    @Test
    void givenTwoStoredGraphics_whenOneIsDeleted_thenItsRowAndFileAreGoneAndTheOtherStays() throws Exception {
        // given
        String prefix = "Test_AttDel_" + UUID.randomUUID().toString().substring(0, 6);
        fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        UUID raceId = fixture.race().getId();
        Path folder = Files.createDirectories(Path.of(uploadDir, "races", raceId.toString()));
        Path deleted = Files.writeString(folder.resolve("settings.png"), "x");
        Path kept = Files.writeString(folder.resolve("lineup.png"), "x");
        UUID settings = store(raceId, "Settings", "settings.png");
        UUID lineup = store(raceId, "Lineups", "lineup.png");

        // when
        mockMvc.perform(post("/admin/races/attachments/" + settings + "/delete"))
                .andExpect(redirectedUrl("/admin/races/" + raceId));

        // then
        assertThat(attachments.findById(settings)).as("deleted row").isEmpty();
        assertThat(attachments.findById(lineup)).as("other row").isPresent();
        assertThat(deleted).doesNotExist();
        assertThat(kept).exists();
    }

    @Test
    void givenEmptyGroupAndPhase_whenTheyAreDeleted_thenTheirRowsAreGone() throws Exception {
        // given
        String prefix = "Test_PhaseDel_" + UUID.randomUUID().toString().substring(0, 6);
        fixture = tx.execute(status -> helper.createFullSeasonFixture(prefix));
        UUID seasonId = fixture.season().getId();
        UUID phaseId = phaseService.create(seasonId, PhaseType.PLACEMENT, PhaseLayout.GROUPS, 5, prefix, null, null,
                SeasonFormat.LEAGUE, null, null, null, 1, null).getId();
        UUID groupId = tx.execute(status -> groups.save(new SeasonPhaseGroup(phases.findById(phaseId).orElseThrow(), "Test Group", 0)).getId());

        // when
        String phase = "/admin/seasons/" + seasonId + "/phases/" + phaseId;
        mockMvc.perform(post(phase + "/groups/" + groupId + "/delete")).andExpect(status().is3xxRedirection());
        boolean groupGone = groups.findById(groupId).isEmpty();
        mockMvc.perform(post(phase + "/delete")).andExpect(status().is3xxRedirection());

        // then
        assertThat(groupGone).as("group deleted").isTrue();
        assertThat(phases.findById(phaseId)).as("phase deleted").isEmpty();
    }

    private UUID store(UUID raceId, String name, String file) {
        return tx.execute(status -> attachments.save(new RaceAttachment(races.findById(raceId).orElseThrow(), AttachmentType.FILE, name,
                "/uploads/races/" + raceId + "/" + file)).getId());
    }
}
