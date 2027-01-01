package org.ctc.discord.cards;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.ctc.domain.model.Season;
import org.ctc.domain.stats.StatsPeriod;
import org.ctc.domain.stats.TeamStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TeamStatsCardPainterTest {
    private static final Color BLUE = new Color(0x1d7aff);
    private static final Color DARK = new Color(0x0b0b0d);
    private final TeamStatsCardPainter painter = new TeamStatsCardPainter();

    @Test
    void givenAlltimeFigures_whenLayingOut_thenEveryValueStandsAtItsPlace() {
        // when
        var texts = texts(alltime("Test Racing Alpha", 0, 1, 1));
        // then
        assertThat(texts).extracting(CardText::value).containsExactly("ALLTIME", "2", "of 16", "84", "Test Racing Alpha", "T-ALF",
                "46", "61%", "28", "18", "3613", "3368", "+245", "57", "4 seasons · 1 playoff · 1 title · best 3rd");
        assertThat(texts.subList(6, 14)).extracting(CardText::x, CardText::baseline).containsExactly(tuple(142, 1134), tuple(574, 1134),
                tuple(142, 1320), tuple(574, 1320), tuple(142, 1506), tuple(574, 1506), tuple(142, 1692), tuple(574, 1692));
    }

    @Test
    void givenDrawsAndNoPlayoffs_whenLayingOut_thenTheBottomLineNamesOnlyWhatThereIs() {
        // when / then
        assertThat(texts(alltime("Test Racing Alpha", 2, 0, 0)).getLast().value()).isEqualTo("4 seasons · best 3rd · 2 draws");
    }

    @Test
    void givenSeason_whenLayingOut_thenTheBottomLineNamesGroupAndPlayoffResult() {
        // when
        var full = texts(season("Group A", 1, "Semifinal", 1, 712, 976));
        var bare = texts(season(null, 0, null, 1, 712, 976));
        // then
        assertThat(full).extracting(CardText::value).contains("SEASON 3 - 2025", "-264").endsWith("10", "Group A · Semifinal · 1 draw");
        assertThat(bare).extracting(CardText::value).as("no empty line").endsWith("-264", "10");
    }

    @Test
    void givenNoDifferenceAndNoRank_whenLayingOut_thenShowZeroWithoutASignAndADash() {
        // when
        var values = texts(season(null, 0, null, 0, 700, 700)).stream().map(CardText::value).toList();
        // then
        assertThat(values).contains("-", "0").noneMatch(value -> value.startsWith("of ") || value.startsWith("+"));
    }

    @Test
    void givenBackground_whenPainting_thenFiguresTakeItsColours() throws Exception {
        // when
        var onYellow = paint(alltime("Test Racing Alpha", 0, 1, 1), Color.YELLOW);
        var onBlue = paint(alltime("Test Racing Alpha", 0, 1, 1), new Color(0x000088));
        // then
        assertThat(colours(onYellow, 116, 300, 300, 438)).as("the rank has the colour of the rail").contains(BLUE.getRGB());
        assertThat(colours(onYellow, 120, 960, 790, 850)).as("dark name on a bright bar").contains(DARK.getRGB()).doesNotContain(Color.WHITE.getRGB());
        assertThat(colours(onBlue, 120, 960, 790, 850)).as("white name on a dark bar").contains(Color.WHITE.getRGB());
        assertThat(colours(onBlue, 400, 680, 918, 972)).as("short name and its frame").contains(Color.PINK.getRGB());
        assertThat(onBlue.getRGB(0, 0)).isEqualTo(BLUE.getRGB());
    }

    @Test
    void givenLongestName_whenPainting_thenItStaysInsideTheBar() throws Exception {
        // when
        var card = paint(alltime("W".repeat(60), 0, 1, 1), Color.YELLOW);
        // then
        assertThat(colours(card, 84, 119, 752, 889)).containsExactly(Color.YELLOW.getRGB());
        assertThat(colours(card, 961, 996, 752, 889)).containsExactly(Color.YELLOW.getRGB());
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 12, 20, 60})
    void givenNameOfAnyLength_whenPainting_thenItStandsInTheMiddleOfTheBar(int letters) throws Exception {
        // when
        var card = paint(alltime("H".repeat(letters), 0, 1, 1), Color.YELLOW);
        // then
        var rows = IntStream.rangeClosed(752, 889)
                .filter(y -> IntStream.rangeClosed(120, 960).anyMatch(x -> card.getRGB(x, y) == DARK.getRGB())).summaryStatistics();
        assertThat((rows.getMin() + rows.getMax()) / 2.0).isCloseTo(820.5, within(1.5));
    }

    @Test
    void givenUnusableBackground_whenPainting_thenEmpty() throws Exception {
        // given
        var stats = alltime("Test Racing Alpha", 0, 1, 1);
        byte[] whole = png(background(1080, 1920, Color.YELLOW));
        // when / then
        assertThat(painter.paint(stats, new byte[]{1, 2, 3})).as("no picture").isEmpty();
        assertThat(painter.paint(stats, Arrays.copyOf(whole, 60))).as("cut off").isEmpty();
        assertThat(painter.paint(stats, png(background(1080, 1080, Color.YELLOW)))).as("another size").isEmpty();
    }

    private BufferedImage paint(TeamStats stats, Color bar) throws IOException {
        byte[] card = painter.paint(stats, png(background(1080, 1920, bar))).orElseThrow();
        return ImageIO.read(new ByteArrayInputStream(card));
    }

    private static List<Integer> colours(BufferedImage card, int left, int right, int top, int bottom) {
        return IntStream.rangeClosed(left, right).boxed()
                .flatMap(x -> IntStream.rangeClosed(top, bottom).mapToObj(y -> card.getRGB(x, y))).distinct().toList();
    }

    private static BufferedImage background(int width, int height, Color bar) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(BLUE);
        graphics.fillRect(0, 0, 26, height);
        graphics.setColor(Color.PINK);
        graphics.fillRect(42, 0, 6, height);
        graphics.setColor(bar);
        graphics.fillRect(84, 752, 913, 138);
        graphics.dispose();
        return image;
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static List<CardText> texts(TeamStats stats) {
        return TeamStatsCardPainter.texts(stats, BLUE, Color.WHITE, Color.PINK, new Font(Font.SANS_SERIF, Font.PLAIN, 12));
    }

    private static TeamStats alltime(String name, int draws, int playoffs, int titles) {
        return new TeamStats(UUID.randomUUID(), name, "T-ALF", StatsPeriod.of(null, List.of(), false), 2, 16, null, 46, 28, draws, 18,
                3613, 3368, 84, 57, null, 4, "3rd in Test Season", 3, playoffs, titles, List.of(), null);
    }

    private static TeamStats season(String group, int draws, String playoffResult, int rank, int pointsFor, int pointsAgainst) {
        var season = new Season("Test", 2025, 3);
        season.setId(UUID.randomUUID());
        season.setDescription("Season 3 - 2025");
        return new TeamStats(UUID.randomUUID(), "Test Racing Alpha", "T-ALF", StatsPeriod.of(season, List.of(season), false), rank, 12, group,
                10, 2, draws, 8, pointsFor, pointsAgainst, 6, 10, playoffResult, 0, null, 0, 0, 0, List.of(), null);
    }
}
