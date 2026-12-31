package org.ctc.discord.cards;

import static org.ctc.domain.stats.StatsFormat.count;
import static org.ctc.domain.stats.StatsFormat.decimal;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.stats.DriverStats;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Writes the figures of a driver onto the fixed card background, without a browser. */
@Slf4j
@Component
public class DriverCardPainter {
    private static final String BACKGROUND = "discord/driver-card-background.png";
    private static final String FONT = "static/admin/fonts/ConthraxSb.ttf";
    private static final int SMALLEST = 20;
    private static final FontRenderContext METRICS = new FontRenderContext(null, true, true);
    private static final Color YELLOW = new Color(0xffdd00);
    private static final Color BLACK = new Color(0x0b0b0d);
    private static final Color GREY = new Color(0xc4c4c8);
    private Assets assets;

    enum Align { LEFT, CENTER, RIGHT }

    record Text(String value, int x, int baseline, int size, int maxWidth, Align align, Color color) { }

    record Fitted(String value, Font font, double width) { }

    private record Assets(BufferedImage background, Font font) { }

    /** The card as PNG, or empty when it could not be drawn. */
    public Optional<byte[]> paint(DriverStats stats) {
        try {
            var loaded = assets();
            var card = new BufferedImage(loaded.background().getWidth(), loaded.background().getHeight(), BufferedImage.TYPE_INT_RGB);
            var graphics = card.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                graphics.drawImage(loaded.background(), 0, 0, null);
                for (var text : texts(stats)) {
                    var fitted = fit(text, loaded.font());
                    double shift = switch (text.align()) { case LEFT -> 0; case CENTER -> fitted.width() / 2; case RIGHT -> fitted.width(); };
                    graphics.setFont(fitted.font());
                    graphics.setColor(text.color());
                    graphics.drawString(fitted.value(), (float) (text.x() - shift), text.baseline());
                }
            } finally {
                graphics.dispose();
            }
            var png = new ByteArrayOutputStream();
            try (var out = new MemoryCacheImageOutputStream(png)) {
                if (!ImageIO.write(card, "png", out)) throw new IOException("No PNG writer");
            }
            return Optional.of(png.toByteArray());
        } catch (IOException | FontFormatException | RuntimeException | LinkageError failure) {
            log.warn("The driver card could not be drawn: {}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    static List<Text> texts(DriverStats stats) {
        var texts = new ArrayList<Text>();
        texts.add(new Text(stats.period().title().toUpperCase(Locale.ROOT), 960, 153, 27, 420, Align.RIGHT, YELLOW));
        texts.add(new Text(stats.rank() > 0 ? String.valueOf(stats.rank()) : "-", 116, 438, 180, 315, Align.LEFT, YELLOW));
        if (stats.rank() > 0) texts.add(new Text("of " + stats.ranked(), 120, 488, 34, 360, Align.LEFT, Color.WHITE));
        texts.add(new Text(String.valueOf(stats.points()), 116, 682, 120, 325, Align.LEFT, Color.WHITE));
        texts.add(new Text(stats.psnId(), 540, 848, 78, 840, Align.CENTER, BLACK));
        boolean named = stats.nickname() != null && !stats.nickname().isBlank() && !stats.nickname().equalsIgnoreCase(stats.psnId());
        if (named) texts.add(new Text(stats.nickname(), 540, 944, 40, 840, Align.CENTER, Color.WHITE));
        if (!stats.teams().isEmpty()) {
            String teams = String.join(", ", stats.teams()) + (stats.moreTeams() > 0 ? " +" + stats.moreTeams() : "");
            texts.add(new Text(teams, 540, named ? 992 : 944, 30, 840, Align.CENTER, GREY));
        }
        var values = List.of(String.valueOf(stats.races()), String.valueOf(stats.wins()), String.valueOf(stats.podiums()), String.valueOf(stats.poles()),
                String.valueOf(stats.fastestLaps()), stats.bestPosition() == 0 ? "-" : "P" + stats.bestPosition(),
                stats.averagePosition() == null ? "-" : "P" + decimal(stats.averagePosition()), decimal(stats.averagePoints()));
        for (int cell = 0; cell < values.size(); cell++) {
            texts.add(new Text(values.get(cell), 142 + cell % 2 * 432, 1134 + cell / 2 * 186, 100, 370, Align.LEFT, Color.WHITE));
        }
        var extras = new ArrayList<String>();
        if (stats.period().alltime()) extras.add(count(stats.seasons(), "season"));
        if (stats.guestRaces() > 0) extras.add(count(stats.guestRaces(), "guest race"));
        if (stats.disqualifications() > 0) extras.add(count(stats.disqualifications(), "DSQ"));
        if (!extras.isEmpty()) texts.add(new Text(String.join(" · ", extras), 540, 1806, 30, 800, Align.CENTER, GREY));
        return texts;
    }

    /** Shrinks the text to its width and cuts it only at the smallest size. */
    static Fitted fit(Text text, Font base) {
        int size = text.size();
        var font = base.deriveFont((float) size);
        while (size > SMALLEST && !fits(font, text.value(), text.maxWidth())) {
            size = Math.max(SMALLEST, size - 2);
            font = base.deriveFont((float) size);
        }
        String value = text.value();
        for (int length = value.length() - 1; length > 0 && !fits(font, value, text.maxWidth()); length--) {
            value = text.value().substring(0, length).stripTrailing() + "…";
        }
        return new Fitted(value, font, width(font, value));
    }

    private static boolean fits(Font font, String value, int maxWidth) { return width(font, value) <= maxWidth; }

    private static double width(Font font, String value) { return font.getStringBounds(value, METRICS).getWidth(); }

    private synchronized Assets assets() throws IOException, FontFormatException {
        if (assets == null) {
            try (var image = new ClassPathResource(BACKGROUND).getInputStream(); var font = new ClassPathResource(FONT).getInputStream()) {
                assets = new Assets(ImageIO.read(image), Font.createFont(Font.TRUETYPE_FONT, font));
            }
        }
        return assets;
    }
}
