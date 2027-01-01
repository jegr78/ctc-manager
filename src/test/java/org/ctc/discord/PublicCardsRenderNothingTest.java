package org.ctc.discord;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PublicCardsRenderNothingTest {

    @ParameterizedTest
    @ValueSource(strings = {"discord/picks/StatsInteractionHandler", "discord/picks/TeamCardInteractionHandler", "discord/picks/PublicAnswers",
            "discord/cards/DriverCardPainter", "discord/cards/TeamStatsCardPainter", "discord/cards/CardText", "admin/service/StoredTeamCards"})
    void givenPublicCommand_whenReadingItsSource_thenItCannotRenderATeamCard(String type) throws IOException {
        // when
        String source = Files.readString(Path.of("src/main/java/org/ctc", type + ".java"));
        // then
        assertThat(source).as("a request from Discord must never start a browser").doesNotContain("generateCard", "generateAllCards", "generateWithStatsBackground", "cardBefore",
                "cardsBefore", "cardsAfter", "renderAhead", "TeamCardRenderer", "SandboxedHtmlRenderer",
                "ensureCardOnDisk", "DiscordPostService", "playwright");
    }
}
