package org.ctc.backup.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.ctc.TestHelper;
import org.ctc.testsupport.CtcDevSpringBootContext;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@CtcDevSpringBootContext
@Tag("integration")
@Transactional
class BackupSelfReferenceBatchIT {
    private static final int ROWS = 501;
    @Autowired BackupImportService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestHelper helper;
    @Autowired EntityManager entityManager;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void givenFirstRowReferencingARowOfTheNextBatch_whenRestoring_thenSetEverySelfReference(@TempDir Path directory) throws Exception {
        // given
        String season = helper.createSeason("Test_SelfReference").getId().toString();
        entityManager.flush();
        String phase = UUID.randomUUID().toString(), playoff = UUID.randomUUID().toString(), round = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO season_phases (id,season_id,sort_index,phase_type,layout) VALUES ('" + phase + "','" + season + "',7,'PLAYOFF','BRACKET')");
        jdbc.update("INSERT INTO playoffs (id,name,phase_id) VALUES ('" + playoff + "','Test self reference','" + phase + "')");
        jdbc.update("INSERT INTO playoff_rounds (id,playoff_id,label,round_index) VALUES ('" + round + "','" + playoff + "','Test round',0)");
        var teams = json.createArrayNode();
        var seasonTeams = json.createArrayNode();
        var matchups = json.createArrayNode();
        for (int i = 0; i < ROWS; i++) {
            var team = row(teams).put("name", "Test self reference " + i).put("shortName", "TSR" + i);
            row(seasonTeams).put("season", season).put("team", team.path("id").textValue());
            row(matchups).put("round", round).put("bracketPosition", i).put("bye", false).put("decidedByTieBreak", false).put("notPlayed", false).putNull("manualTeam2Home")
                    .put("pickWindowVersion", 0).putNull("pickDeadlineOverride")
                    .putNull("streamLink").putNull("streamer");
        }
        referenceLast(teams, "parentTeam");
        referenceLast(seasonTeams, "successor");
        referenceLast(matchups, "nextMatchup");
        referenceLast(matchups, "loserNextMatchup");
        var archive = directory.resolve("self-references.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            write(zip, "teams", teams);
            write(zip, "season-teams", seasonTeams);
            write(zip, "playoff-matchups", matchups);
        }
        // when
        service.restoreAll(archive, new LinkedHashMap<>());
        // then
        assertReference("teams", "parent_team_id", teams);
        assertReference("season_teams", "successor_season_team_id", seasonTeams);
        assertReference("playoff_matchups", "next_matchup_id", matchups);
        assertReference("playoff_matchups", "loser_next_matchup_id", matchups);
    }

    private ObjectNode row(ArrayNode rows) {
        return rows.addObject().put("id", UUID.randomUUID().toString())
                .put("createdAt", "2026-12-01T12:00:00").put("updatedAt", "2026-12-01T12:00:00");
    }

    private static void referenceLast(ArrayNode rows, String field) {
        ((ObjectNode) rows.get(0)).set(field, rows.get(ROWS - 1).get("id"));
    }

    private void write(ZipOutputStream zip, String slug, ArrayNode rows) throws Exception {
        zip.putNextEntry(new ZipEntry("data/" + slug + ".json"));
        zip.write(json.writeValueAsBytes(rows));
        zip.closeEntry();
    }

    private void assertReference(String table, String column, ArrayNode rows) {
        assertThat(jdbc.queryForObject("SELECT " + column + " FROM " + table + " WHERE id = ?", UUID.class,
                UUID.fromString(rows.get(0).get("id").textValue())))
                .as("the first row of %s references the last one", table).isEqualTo(UUID.fromString(rows.get(ROWS - 1).get("id").textValue()));
    }
}
