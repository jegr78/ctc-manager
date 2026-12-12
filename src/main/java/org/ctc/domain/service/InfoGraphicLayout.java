package org.ctc.domain.service;

import java.util.List;
import org.ctc.domain.exception.ValidationException;

/** Chooses the bullet font size of an info graphic from an estimate of the wrapped text height in its 1920×1080 body. */
public final class InfoGraphicLayout {
    public static final int MAX_FONT_SIZE = 52;
    public static final int MIN_FONT_SIZE = 30;
    static final int BODY_WIDTH = 1700;
    static final int BODY_HEIGHT = 720;
    private static final double CHAR_WIDTH = 0.62;
    private static final double LINE_HEIGHT = 1.25;
    private static final double BULLET_GAP = 0.45;

    private InfoGraphicLayout() {
    }

    public static int fontSize(List<String> bullets) {
        for (int size = MAX_FONT_SIZE; size >= MIN_FONT_SIZE; size -= 2) {
            if (height(bullets, size) <= BODY_HEIGHT) return size;
        }
        throw new ValidationException("The text does not fit on the graphic. Shorten or remove bullets.");
    }

    private static double height(List<String> bullets, int size) {
        int maxChars = (int) (BODY_WIDTH / (CHAR_WIDTH * size));
        int lines = bullets.stream().mapToInt(bullet -> lineCount(bullet, maxChars)).sum();
        return lines * size * LINE_HEIGHT + Math.max(0, bullets.size() - 1) * size * BULLET_GAP;
    }

    static int lineCount(String text, int maxChars) {
        int lines = 1;
        int used = 0;
        for (String word : text.split("\\s+")) {
            int length = word.length();
            if (used > 0 && used + 1 + length <= maxChars) {
                used += 1 + length;
                continue;
            }
            if (used > 0) lines++;
            used = length;
            while (used > maxChars) {
                lines++;
                used -= maxChars;
            }
        }
        return lines;
    }
}
