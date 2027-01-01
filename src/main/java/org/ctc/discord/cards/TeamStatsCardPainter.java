package org.ctc.discord.cards;

import static org.ctc.domain.stats.StatsFormat.count;
import static org.ctc.domain.stats.StatsFormat.ordinal;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.geom.RoundRectangle2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.cards.CardText.Align;
import org.ctc.domain.service.ImagePixels;
import org.ctc.domain.stats.TeamStats;
import org.springframework.stereotype.Component;

/** Writes name and figures of a team onto the background stored with its team card, without a browser. */
@Slf4j
@Component
public class TeamStatsCardPainter {
    private static final int WIDTH = 1080;
    private static final int HEIGHT = 1920;
    private static final Color BLACK = new Color(0x0b0b0d);
    private static final Color GREY = new Color(0xc4c4c8);
    private static final double BRIGHT = 140;
    private static final int BAR_MIDDLE = 821;
    private Font font;

    /** The card as PNG, or empty when the background is unusable. Its colours come from the background, so both always match. */
    public Optional<byte[]> paint(TeamStats stats, byte[] background) {
        try {
            var image = ImagePixels.decode(background);
            if (image == null || image.getWidth() != WIDTH || image.getHeight() != HEIGHT) return Optional.empty();
            var team = new Color(image.getRGB(10, 0));
            var accent = new Color(image.getRGB(45, 0));
            var bar = new Color(image.getRGB(WIDTH / 2, 754));
            double brightness = 0.2126 * bar.getRed() + 0.7152 * bar.getGreen() + 0.0722 * bar.getBlue();
            var base = font();
            var texts = texts(stats, team, brightness > BRIGHT ? BLACK : Color.WHITE, accent, base);
            return Optional.of(CardText.draw(image, base, texts, graphics -> frame(graphics, shortName(stats, accent), base)));
        } catch (IOException | FontFormatException | RuntimeException | LinkageError failure) {
            log.warn("The team stats card could not be drawn: {}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    static List<CardText> texts(TeamStats stats, Color team, Color onBar, Color accent, Font font) {
        var texts = new ArrayList<CardText>();
        texts.add(new CardText(stats.period().title().toUpperCase(Locale.ROOT), 960, 153, 27, 420, Align.RIGHT, team));
        texts.add(new CardText(stats.rank() > 0 ? String.valueOf(stats.rank()) : "-", 116, 438, 180, 315, Align.LEFT, team));
        if (stats.rank() > 0) texts.add(new CardText("of " + stats.ranked(), 120, 488, 34, 360, Align.LEFT, Color.WHITE));
        texts.add(new CardText(String.valueOf(stats.matchPoints()), 116, 682, 120, 325, Align.LEFT, Color.WHITE));
        texts.add(new CardText(stats.name(), 540, 0, 78, 840, Align.CENTER, onBar).centredOn(BAR_MIDDLE, font));
        texts.add(shortName(stats, accent));
        var values = List.of(String.valueOf(stats.played()), stats.winRate() + "%", String.valueOf(stats.wins()), String.valueOf(stats.losses()),
                String.valueOf(stats.pointsFor()), String.valueOf(stats.pointsAgainst()),
                (stats.difference() > 0 ? "+" : "") + stats.difference(), String.valueOf(stats.races()));
        for (int cell = 0; cell < values.size(); cell++) {
            texts.add(new CardText(values.get(cell), 142 + cell % 2 * 432, 1134 + cell / 2 * 186, 100, 370, Align.LEFT, Color.WHITE));
        }
        var extras = extras(stats);
        if (!extras.isEmpty()) texts.add(new CardText(String.join(" · ", extras), 540, 1806, 30, 800, Align.CENTER, GREY));
        return texts;
    }

    private static List<String> extras(TeamStats stats) {
        var extras = new ArrayList<String>();
        if (stats.period().alltime()) {
            extras.add(count(stats.seasons(), "season"));
            if (stats.playoffAppearances() > 0) extras.add(count(stats.playoffAppearances(), "playoff"));
            if (stats.titles() > 0) extras.add(count(stats.titles(), "title"));
            if (stats.bestPlace() > 0) extras.add("best " + ordinal(stats.bestPlace()));
        } else {
            if (stats.group() != null) extras.add(stats.group());
            if (stats.playoffResult() != null) extras.add(stats.playoffResult());
        }
        if (stats.draws() > 0) extras.add(count(stats.draws(), "draw"));
        return extras;
    }

    private static CardText shortName(TeamStats stats, Color accent) {
        return new CardText(stats.shortName(), 540, 954, 25, 400, Align.CENTER, accent, 0.28);
    }

    private static void frame(Graphics2D graphics, CardText shortName, Font font) {
        double width = shortName.fit(font).width() + 56;
        graphics.setColor(shortName.color());
        graphics.setStroke(new BasicStroke(2));
        graphics.draw(new RoundRectangle2D.Double(shortName.x() - width / 2, 919, width, 52, 8, 8));
    }

    private synchronized Font font() throws IOException, FontFormatException {
        if (font == null) font = CardText.font();
        return font;
    }
}
