package org.ctc.discord.cards;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.TextAttribute;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.core.io.ClassPathResource;

/** A text on a card with its place; {@code tracking} spaces the letters by a part of the font size. */
record CardText(String value, int x, int baseline, int size, int maxWidth, Align align, Color color, double tracking) {
    private static final String FONT = "static/admin/fonts/ConthraxSb.ttf";
    private static final int SMALLEST = 20;
    private static final FontRenderContext METRICS = new FontRenderContext(null, true, true);

    enum Align { LEFT, CENTER, RIGHT }

    record Fitted(String value, Font font, double width) { }

    CardText(String value, int x, int baseline, int size, int maxWidth, Align align, Color color) {
        this(value, x, baseline, size, maxWidth, align, color, 0);
    }

    static Font font() throws IOException, FontFormatException {
        try (var font = new ClassPathResource(FONT).getInputStream()) {
            return Font.createFont(Font.TRUETYPE_FONT, font);
        }
    }

    /** A copy of the background with what {@code before} draws and the texts above it, as PNG. */
    static byte[] draw(BufferedImage background, Font font, List<CardText> texts, Consumer<Graphics2D> before) throws IOException {
        var card = new BufferedImage(background.getWidth(), background.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = card.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            graphics.drawImage(background, 0, 0, null);
            before.accept(graphics);
            for (var text : texts) text.drawOn(graphics, font);
        } finally {
            graphics.dispose();
        }
        var png = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(png)) {
            if (!ImageIO.write(card, "png", out)) throw new IOException("No PNG writer");
        }
        return png.toByteArray();
    }

    /** A text centred on this point by its capital letters, whatever size it shrinks to. */
    static CardText centred(String value, int x, int middle, int size, int maxWidth, Color color, Font base) {
        var fitted = new CardText(value, x, middle, size, maxWidth, Align.CENTER, color).fit(base);
        double capitals = fitted.font().createGlyphVector(METRICS, "H").getVisualBounds().getHeight();
        return new CardText(value, x, (int) Math.round(middle + capitals / 2), size, maxWidth, Align.CENTER, color);
    }

    /** Shrinks the text to its width and cuts it only at the smallest size. */
    Fitted fit(Font base) {
        var spaced = tracking == 0 ? base : base.deriveFont(Map.of(TextAttribute.TRACKING, tracking));
        int fitting = size;
        var font = spaced.deriveFont((float) fitting);
        while (fitting > SMALLEST && !fits(font, value, maxWidth)) {
            fitting = Math.max(SMALLEST, fitting - 2);
            font = spaced.deriveFont((float) fitting);
        }
        String shown = value;
        for (int length = value.length() - 1; length > 0 && !fits(font, shown, maxWidth); length--) {
            shown = value.substring(0, length).stripTrailing() + "…";
        }
        return new Fitted(shown, font, width(font, shown));
    }

    private void drawOn(Graphics2D graphics, Font base) {
        var fitted = fit(base);
        double shift = switch (align) { case LEFT -> 0; case CENTER -> fitted.width() / 2; case RIGHT -> fitted.width(); };
        graphics.setFont(fitted.font());
        graphics.setColor(color);
        graphics.drawString(fitted.value(), (float) (x - shift), baseline);
    }

    private static boolean fits(Font font, String value, int maxWidth) { return width(font, value) <= maxWidth; }

    private static double width(Font font, String value) { return font.getStringBounds(value, METRICS).getWidth(); }
}
