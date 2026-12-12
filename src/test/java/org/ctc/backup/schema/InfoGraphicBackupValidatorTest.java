package org.ctc.backup.schema;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InfoGraphicBackupValidatorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SEASON = UUID.randomUUID().toString();

    @Test
    void givenValidRowOfAnArchivedSeason_whenValidating_thenAccepted() {
        // given
        var validator = validator(30);

        // when / then
        assertThatCode(() -> {
            validator.accept("info_graphics", row("quick-facts"));
            validator.validate();
        }).doesNotThrowAnyException();
    }

    @Test
    void givenSchema29WithInfoGraphicRow_whenAccepting_thenRejected() {
        // when / then
        assertThatThrownBy(() -> validator(29).accept("info_graphics", row("quick-facts")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("backup schema 30");
    }

    @Test
    void givenSeasonMissingFromTheArchive_whenAccepting_thenRejected() {
        // given
        var validator = new InfoGraphicBackupValidator(30);

        // when / then
        assertThatThrownBy(() -> validator.accept("info_graphics", row("quick-facts")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("season");
    }

    @Test
    void givenDuplicateSlugInOneSeason_whenAccepting_thenRejected() {
        // given
        var validator = validator(30);
        validator.accept("info_graphics", row("quick-facts"));

        // when / then
        assertThatThrownBy(() -> validator.accept("info_graphics", row("quick-facts")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("slug");
    }

    @Test
    void givenInvalidSlugOrTexts_whenAccepting_thenRejected() {
        // when / then
        assertThatThrownBy(() -> validator(30).accept("info_graphics", row("Quick Facts")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator(30).accept("info_graphics", row("a").put("titleLine1", "x".repeat(21))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator(30).accept("info_graphics", row("a").put("bullets", " \n ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator(30).accept("info_graphics", row("a").put("showInStream", "yes")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void givenDiscordPostOfAnUnknownInfoGraphic_whenValidating_thenRejected() {
        // given
        var validator = validator(30);
        var post = JSON.createObjectNode().put("infoGraphicId", UUID.randomUUID().toString());

        // when / then
        assertThatThrownBy(() -> validator.accept("discord_post", post))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("info graphic");
    }

    @Test
    void givenDiscordPostOfAnArchivedInfoGraphic_whenValidating_thenAccepted() {
        // given
        var validator = validator(30);
        var graphic = row("quick-facts");
        validator.accept("info_graphics", graphic);
        var post = JSON.createObjectNode().put("infoGraphicId", graphic.get("id").asText());

        // when / then
        assertThatCode(() -> validator.accept("discord_post", post)).doesNotThrowAnyException();
    }

    private static InfoGraphicBackupValidator validator(int version) {
        var validator = new InfoGraphicBackupValidator(version);
        validator.accept("seasons", JSON.createObjectNode().put("id", SEASON));
        return validator;
    }

    private static ObjectNode row(String slug) {
        return JSON.createObjectNode()
                .put("id", UUID.randomUUID().toString())
                .put("season", SEASON)
                .put("sortIndex", 0)
                .put("titleLine1", "Quick")
                .put("titleLine2", "Facts")
                .put("footer", "Game On!")
                .put("bullets", "One\nTwo")
                .put("slug", slug)
                .put("showInStream", true)
                .put("createdAt", "2026-12-12T10:00:00")
                .put("updatedAt", "2026-12-12T10:00:00");
    }
}
