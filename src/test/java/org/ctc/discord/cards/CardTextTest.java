package org.ctc.discord.cards;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.ctc.discord.cards.CardText.Align;
import org.junit.jupiter.api.Test;

class CardTextTest {

    @Test
    void givenLongTexts_whenFitting_thenTheyShrinkAndAreCutOnlyAtTheSmallestSize() throws Exception {
        // given
        var name = new CardText("WWWW_Longest-ID_W", 540, 848, 78, 840, Align.CENTER, null);
        var teams = new CardText("Test Motorsport Community Racing Alpha, ".repeat(4), 540, 992, 30, 840, Align.CENTER, null);
        // when
        var shrunk = name.fit(CardText.font());
        var cut = teams.fit(CardText.font());
        // then
        assertThat(shrunk.value()).isEqualTo(name.value());
        assertThat(shrunk.width()).isLessThanOrEqualTo(840);
        assertThat(shrunk.font().getSize()).isBetween(21, 77);
        assertThat(cut.value()).startsWith("Test Motorsport").endsWith("…");
        assertThat(cut.width()).isLessThanOrEqualTo(840);
        assertThat(cut.font().getSize()).isEqualTo(20);
    }

    @Test
    void givenBackground_whenDrawing_thenItIsCopiedAndNotChanged() throws Exception {
        // given
        var background = new BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB);
        background.setRGB(0, 0, 0xFF1D7AFF);
        // when
        var card = ImageIO.read(new ByteArrayInputStream(CardText.draw(background, CardText.font(),
                List.of(new CardText("42", 20, 80, 60, 160, Align.LEFT, Color.WHITE)), graphics -> { })));
        // then
        assertThat(card.getRGB(0, 0)).isEqualTo(0xFF1D7AFF);
        assertThat(IntStream.range(20, 120).filter(x -> card.getRGB(x, 60) == 0xFFFFFFFF).count()).as("the text is drawn").isPositive();
        assertThat(IntStream.range(20, 120).filter(x -> background.getRGB(x, 60) != 0).count()).as("the background stays reusable").isZero();
    }
}
