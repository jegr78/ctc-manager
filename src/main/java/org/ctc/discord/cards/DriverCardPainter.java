package org.ctc.discord.cards;

import static org.ctc.domain.stats.StatsFormat.count;
import static org.ctc.domain.stats.StatsFormat.decimal;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.imageio.ImageIO;
import lombok.extern.slf4j.Slf4j;
import org.ctc.discord.cards.CardText.Align;
import org.ctc.domain.stats.DriverStats;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Writes the figures of a driver onto the fixed card background, without a browser. */
@Slf4j
@Component
public class DriverCardPainter {
    private static final String BACKGROUND = "discord/driver-card-background.png";
    private static final Color YELLOW = new Color(0xffdd00);
    private static final Color BLACK = new Color(0x0b0b0d);
    private static final Color GREY = new Color(0xc4c4c8);
    private Assets assets;

    private record Assets(BufferedImage background, Font font) { }

    /** The card as PNG, or empty when it could not be drawn. */
    public Optional<byte[]> paint(DriverStats stats) {
        try {
            var loaded = assets();
            return Optional.of(CardText.draw(loaded.background(), loaded.font(), texts(stats), graphics -> { }));
        } catch (IOException | FontFormatException | RuntimeException | LinkageError failure) {
            log.warn("The driver card could not be drawn: {}", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    static List<CardText> texts(DriverStats stats) {
        var texts = new ArrayList<CardText>();
        texts.add(new CardText(stats.period().title().toUpperCase(Locale.ROOT), 960, 153, 27, 420, Align.RIGHT, YELLOW));
        texts.add(new CardText(stats.rank() > 0 ? String.valueOf(stats.rank()) : "-", 116, 438, 180, 315, Align.LEFT, YELLOW));
        if (stats.rank() > 0) texts.add(new CardText("of " + stats.ranked(), 120, 488, 34, 360, Align.LEFT, Color.WHITE));
        texts.add(new CardText(String.valueOf(stats.points()), 116, 682, 120, 325, Align.LEFT, Color.WHITE));
        texts.add(new CardText(stats.psnId(), 540, 848, 78, 840, Align.CENTER, BLACK));
        boolean named = stats.nickname() != null && !stats.nickname().isBlank() && !stats.nickname().equalsIgnoreCase(stats.psnId());
        if (named) texts.add(new CardText(stats.nickname(), 540, 944, 40, 840, Align.CENTER, Color.WHITE));
        if (!stats.teams().isEmpty()) {
            String teams = String.join(", ", stats.teams()) + (stats.moreTeams() > 0 ? " +" + stats.moreTeams() : "");
            texts.add(new CardText(teams, 540, named ? 992 : 944, 30, 840, Align.CENTER, GREY));
        }
        var values = List.of(String.valueOf(stats.races()), String.valueOf(stats.wins()), String.valueOf(stats.podiums()), String.valueOf(stats.poles()),
                String.valueOf(stats.fastestLaps()), stats.bestPosition() == 0 ? "-" : "P" + stats.bestPosition(),
                stats.averagePosition() == null ? "-" : "P" + decimal(stats.averagePosition()), decimal(stats.averagePoints()));
        for (int cell = 0; cell < values.size(); cell++) {
            texts.add(new CardText(values.get(cell), 142 + cell % 2 * 432, 1134 + cell / 2 * 186, 100, 370, Align.LEFT, Color.WHITE));
        }
        var extras = new ArrayList<String>();
        if (stats.period().alltime()) extras.add(count(stats.seasons(), "season"));
        if (stats.guestRaces() > 0) extras.add(count(stats.guestRaces(), "guest race"));
        if (stats.disqualifications() > 0) extras.add(count(stats.disqualifications(), "DSQ"));
        if (!extras.isEmpty()) texts.add(new CardText(String.join(" · ", extras), 540, 1806, 30, 800, Align.CENTER, GREY));
        return texts;
    }

    private synchronized Assets assets() throws IOException, FontFormatException {
        if (assets == null) {
            try (var image = new ClassPathResource(BACKGROUND).getInputStream()) {
                assets = new Assets(ImageIO.read(image), CardText.font());
            }
        }
        return assets;
    }
}
