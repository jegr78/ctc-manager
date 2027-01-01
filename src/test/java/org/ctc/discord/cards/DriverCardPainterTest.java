package org.ctc.discord.cards;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Font;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.ctc.discord.cards.DriverCardPainter.Align;
import org.ctc.discord.cards.DriverCardPainter.Text;
import org.ctc.discord.picks.PickGatewayMessage;
import org.ctc.domain.model.Season;
import org.ctc.domain.stats.DriverStats;
import org.ctc.domain.stats.StatsPeriod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;

class DriverCardPainterTest {
    private final DriverCardPainter painter = new DriverCardPainter();

    @Test
    void givenSeasonFigures_whenLayingOut_thenEveryValueStandsAtItsPlace() {
        // when
        var texts = DriverCardPainter.texts(season("Testy"));
        // then
        assertThat(texts).extracting(Text::value).containsExactly("SEASON 5 - 2026", "4", "of 62", "412", "Test_Driver_07", "Testy",
                "Test Racing Alpha", "14", "3", "7", "2", "5", "P1", "P4.6", "29.4", "1 guest race · 1 DSQ");
        assertThat(texts).filteredOn(text -> List.of("14", "3", "7", "2", "5", "P1", "P4.6", "29.4").contains(text.value()))
                .as("two columns of four rows").extracting(Text::x, Text::baseline)
                .containsExactly(tuple(142, 1134), tuple(574, 1134), tuple(142, 1320), tuple(574, 1320),
                        tuple(142, 1506), tuple(574, 1506), tuple(142, 1692), tuple(574, 1692));
        assertThat(texts.getFirst().align()).isEqualTo(Align.RIGHT);
    }

    @Test
    void givenAlltime_whenLayingOut_thenShowTheLastTeamsAndTheSeasons() {
        // given
        var stats = new DriverStats(UUID.randomUUID(), "Test_Driver_07", null, StatsPeriod.of(null, List.of(), false), 128, 214, 10482, 186, 24, 71,
                19, 33, 1, 12.4, 3, 2, 6, List.of("Test Alpha", "Test Beta", "Test Gamma"), 2, null);
        // when / then
        assertThat(DriverCardPainter.texts(stats)).extracting(Text::value)
                .contains("ALLTIME", "Test Alpha, Test Beta, Test Gamma +2", "6 seasons · 3 guest races · 2 DSQs");
    }

    @Test
    void givenNoRankAndOnlyDisqualifications_whenLayingOut_thenShowDashes() {
        // given
        var stats = new DriverStats(UUID.randomUUID(), "Test_Driver_07", null, StatsPeriod.of(null, List.of(), false), 0, 0, 0, 1, 0, 0,
                0, 0, 0, null, 0, 1, 1, List.of(), 0, null);
        // when
        var values = DriverCardPainter.texts(stats).stream().map(Text::value).toList();
        // then
        assertThat(values).filteredOn("-"::equals).as("rank, best and average").hasSize(3);
        assertThat(values).noneMatch(value -> value.startsWith("of ")).noneMatch(String::isEmpty);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {" ", "test_driver_07"})
    void givenNoOwnNickname_whenLayingOut_thenTheTeamMovesUp(String nickname) {
        // when
        var texts = DriverCardPainter.texts(season(nickname));
        // then
        assertThat(texts).hasSize(15).filteredOn(text -> text.value().equals("Test Racing Alpha")).extracting(Text::baseline).containsExactly(944);
    }

    @Test
    void givenLongTexts_whenFitting_thenTheyShrinkAndAreCutOnlyAtTheSmallestSize() throws Exception {
        // given
        var font = Font.createFont(Font.TRUETYPE_FONT, new ClassPathResource("static/admin/fonts/ConthraxSb.ttf").getInputStream());
        var name = new Text("WWWW_Longest-ID_W", 540, 848, 78, 840, Align.CENTER, null);
        var teams = new Text("Test Motorsport Community Racing Alpha, ".repeat(4), 540, 992, 30, 840, Align.CENTER, null);
        // when
        var shrunk = DriverCardPainter.fit(name, font);
        var cut = DriverCardPainter.fit(teams, font);
        // then
        assertThat(shrunk.value()).isEqualTo(name.value());
        assertThat(shrunk.width()).isLessThanOrEqualTo(840);
        assertThat(shrunk.font().getSize()).isBetween(21, 77);
        assertThat(cut.value()).startsWith("Test Motorsport").endsWith("…");
        assertThat(cut.width()).isLessThanOrEqualTo(840);
        assertThat(cut.font().getSize()).isEqualTo(20);
    }

    @Test
    void givenFigures_whenPaintingInParallel_thenEveryCardIsACompletePng() throws Exception {
        // given
        var background = ImageIO.read(new ClassPathResource("discord/driver-card-background.png").getInputStream());
        // when
        var cards = IntStream.range(0, 3).mapToObj(run -> CompletableFuture.supplyAsync(() -> painter.paint(season("Testy")).orElseThrow())).toList();
        // then
        for (var card : cards) {
            assertThat(card.join()).hasSizeLessThan(PickGatewayMessage.Image.MAX_BYTES).isEqualTo(cards.getFirst().join());
            var image = ImageIO.read(new ByteArrayInputStream(card.join()));
            assertThat(new int[]{image.getWidth(), image.getHeight()}).containsExactly(1080, 1920);
            assertThat(image.getRGB(0, 0)).as("the background is there").isEqualTo(background.getRGB(0, 0));
            assertThat(IntStream.range(116, 400).filter(x -> image.getRGB(x, 380) != background.getRGB(x, 380)).count())
                    .as("the rank is drawn").isPositive();
        }
    }

    private static org.assertj.core.groups.Tuple tuple(Object... values) { return org.assertj.core.groups.Tuple.tuple(values); }

    private static DriverStats season(String nickname) {
        var season = new Season("Test", 2026, 5);
        season.setId(UUID.randomUUID());
        season.setDescription("Season 5 - 2026");
        return new DriverStats(UUID.randomUUID(), "Test_Driver_07", nickname, StatsPeriod.of(season, List.of(season), false), 4, 62, 412, 14, 3, 7,
                2, 5, 1, 4.6, 1, 1, 1, List.of("Test Racing Alpha"), 0, null);
    }
}
