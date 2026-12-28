package org.ctc.trailer;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.CarImageKind;
import org.ctc.domain.model.GalleryImage;
import org.ctc.domain.model.PickPublicationContent;
import org.ctc.domain.model.RaceDistanceUnit;
import org.ctc.domain.model.TimeProgressionMode;
import org.ctc.domain.model.TrackImageKind;
import org.ctc.domain.repository.TrackRepository;
import org.ctc.domain.service.CatalogImageService;
import org.ctc.domain.service.FileStorageService;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.ImagePixels;
import org.ctc.domain.service.PngConverter;
import org.ctc.util.LogSanitizer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Prepares the template variables of every trailer scene; images and fonts become data URIs for the offline renderer. */
@Slf4j
@Component
@RequiredArgsConstructor
public class TrailerSceneModel {

    public static final List<String> PLAIN_LAYERS = List.of("background", "foreground");
    public static final List<String> CAR_LAYERS = List.of("background", "car", "foreground");
    private static final String MISSING = "–";

    private final CatalogImageService gallery;
    private final TrackRepository tracks;
    private final FileStorageService files;
    private final PngConverter converter;

    public record Tile(String label, String value, int span) {
    }

    @Transactional(readOnly = true)
    public List<TrailerScene> scenes(TrailerPlan plan) {
        var common = common(plan);
        var scenes = new ArrayList<TrailerScene>();
        scenes.add(scene("intro", scenes.size(), TrailerPlanService.INTRO, PLAIN_LAYERS, common, Map.of()));
        var overview = new HashMap<String, Object>();
        overview.put("pairings", plan.overview().matches());
        int count = plan.overview().matches().size();
        boolean grouped = plan.overview().matches().stream().anyMatch(row -> row.groupName() != null);
        overview.put("pairingsSize", (count <= 4 ? "rows-few" : count <= 8 ? "rows-many" : "rows-dense") + (grouped ? " with-groups" : ""));
        scenes.add(scene("overview", scenes.size(), TrailerPlanService.OVERVIEW, PLAIN_LAYERS, common, overview));
        for (var race : plan.races()) {
            var shared = raceVariables(race);
            scenes.add(scene("race-visual", scenes.size(), TrailerPlanService.RACE_VISUAL, CAR_LAYERS, common, shared));
            scenes.add(scene("race-car", scenes.size(), TrailerPlanService.RACE_CAR, PLAIN_LAYERS, common, shared));
            var settings = new HashMap<>(shared);
            settings.put("tiles", tiles(race.content(), race.distanceUnit()));
            settings.put("carName", race.content().carName());
            settings.put("teamSize", fit(Math.max(race.homeTeam().length(), race.awayTeam().length()), 20, 32));
            scenes.add(scene("race-settings", scenes.size(), TrailerPlanService.RACE_SETTINGS, PLAIN_LAYERS, common, settings));
        }
        scenes.add(scene("outro", scenes.size(), TrailerPlanService.OUTRO, PLAIN_LAYERS, common, Map.of()));
        return List.copyOf(scenes);
    }

    private Map<String, Object> common(TrailerPlan plan) {
        var vars = new HashMap<String, Object>();
        vars.put("title", plan.title());
        vars.put("seasonLabel", plan.seasonLabel());
        vars.put("ctcLogo", classpath("static/admin/img/ctc-logo-white.png", "image/png"));
        vars.put("fontConthrax", classpath("static/admin/fonts/ConthraxSb.woff2", "font/woff2"));
        vars.put("fontBarlow500", classpath("static/admin/fonts/Barlow-Medium.woff2", "font/woff2"));
        vars.put("fontBarlow600", classpath("static/admin/fonts/Barlow-SemiBold.woff2", "font/woff2"));
        vars.put("fontCondensed500", classpath("static/admin/fonts/BarlowCondensed-Medium.woff2", "font/woff2"));
        vars.put("fontCondensed600", classpath("static/admin/fonts/BarlowCondensed-SemiBold.woff2", "font/woff2"));
        vars.put("fontCondensed700", classpath("static/admin/fonts/BarlowCondensed-Bold.woff2", "font/woff2"));
        return vars;
    }

    private Map<String, Object> raceVariables(TrailerRaceScene race) {
        var vars = new HashMap<String, Object>();
        boolean shortName = race.trackShortName() != null && !race.trackShortName().isBlank();
        String headline = shortName ? race.trackShortName() : race.trackName();
        vars.put("headline", headline);
        vars.put("subline", shortName ? race.trackName() : null);
        vars.put("headlineSize", fit(headline.length(), 8, 14, 22));
        vars.put("carName", race.carName());
        vars.put("carNameSize", fit(race.carName().length(), 24, 34));
        vars.put("pairing", race.pairingLabel());
        var shorts = race.pairingLabel().split(" vs ", 2);
        vars.put("homeShort", shorts[0]);
        vars.put("awayShort", shorts.length > 1 ? shorts[1] : "");
        vars.put("homeTeam", race.homeTeam());
        vars.put("awayTeam", race.awayTeam());
        vars.put("homeLogo", race.homeLogo());
        vars.put("awayLogo", race.awayLogo());
        vars.put("homeStanding", race.homeStanding());
        vars.put("awayStanding", race.awayStanding());
        vars.put("groupName", race.groupName());
        var legs = race.legNumbers();
        vars.put("legLabel", legs.isEmpty() ? null : legs.size() == 1 ? "RACE " + legs.getFirst()
                : "RACES " + String.join(" & ", legs.stream().map(String::valueOf).toList()));
        var track = tracks.findById(race.trackId()).orElseThrow();
        vars.put("trackLogo", logo(track.getImageUrl()));
        vars.put("trackBackground", gallery.firstTrackImage(race.trackId(), TrackImageKind.BACKGROUND).map(this::upload).orElse(null));
        vars.put("trackLayout", gallery.firstTrackImage(race.trackId(), TrackImageKind.LAYOUT).map(this::upload).orElse(null));
        vars.put("carCutout", gallery.firstCarImage(race.carId(), CarImageKind.CUTOUT).map(this::upload).orElse(null));
        vars.put("carScene", gallery.firstCarImage(race.carId(), CarImageKind.SCENE).map(this::upload).orElse(null));
        return vars;
    }

    static List<Tile> tiles(PickPublicationContent content, RaceDistanceUnit distance) {
        String progression = content.timeProgressionMode() == TimeProgressionMode.EQUAL_CONDITIONS ? "Equal Conditions"
                : content.timeProgressionMultiplier() == null ? MISSING : content.timeProgressionMultiplier() + "x";
        return List.of(
                new Tile(distance.getLabel(), text(distance.value(content.laps())), 1),
                new Tile("Pit stops", text(content.requiredPitStops()), 1),
                new Tile("Tyre wear", content.tyreWear() == null ? MISSING : "x" + content.tyreWear(), 1),
                new Tile("Fuel use", content.fuelConsumption() == null ? MISSING : "x" + content.fuelConsumption(), 1),
                new Tile("Refuel", content.refuelingSpeed() == null ? MISSING : content.refuelingSpeed() + " l/s", 1),
                new Tile("Initial fuel", text(content.initialFuel()), 1),
                new Tile("Time of day", text(content.timeOfDay()), 1),
                new Tile("Progression", progression, 1),
                new Tile("Slipstream", content.slipstream() == null ? MISSING : content.slipstream().getLabel(), 1),
                new Tile("Mandatory", text(content.mandatoryTyres()), 1),
                new Tile("Start type", content.startType() == null ? MISSING : content.startType().getLabel(), 2),
                new Tile("Tyres", text(content.availableTyres()), 3),
                new Tile("Weather", text(content.weather()), 5));
    }

    /** Whether the opaque pixels are dark on average, so the logo needs inverting on the dark scene. */
    public static boolean isDark(BufferedImage image) {
        double sum = 0;
        long count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                if ((argb >>> 24) < 128) continue;
                sum += (0.2126 * ((argb >> 16) & 0xFF) + 0.7152 * ((argb >> 8) & 0xFF) + 0.0722 * (argb & 0xFF)) / 255;
                count++;
            }
        }
        return count > 0 && sum / count < 0.25;
    }

    /** Inverts grey pixels so dark text turns light; coloured pixels keep their colour. */
    public static BufferedImage brighten(BufferedImage image) {
        var out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int r = (argb >> 16) & 0xFF;
                int g = (argb >> 8) & 0xFF;
                int b = argb & 0xFF;
                int chroma = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                out.setRGB(x, y, chroma < 51 ? (argb & 0xFF000000) | ((255 - r) << 16) | ((255 - g) << 8) | (255 - b) : argb);
            }
        }
        return out;
    }

    /** The track logo as data URI; a dark logo is brightened so it reads on the dark scene, one with too many pixels is left out. */
    private String logo(String url) {
        if (url == null) return null;
        try {
            byte[] stored = Files.readAllBytes(files.resolve(url));
            if (ImagePixels.isTooLarge(stored)) {
                log.warn("The track logo {} is left out: {}", LogSanitizer.sanitize(url), ImagePixels.TOO_LARGE);
                return null;
            }
            var image = ImagePixels.decode(converter.toPng(stored));
            if (image == null || !isDark(image)) return upload(url);
            var png = new java.io.ByteArrayOutputStream();
            ImageIO.write(brighten(image), "png", png);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(png.toByteArray());
        } catch (IOException | IllegalArgumentException | BusinessRuleException unreadable) {
            log.warn("The track logo {} could not be checked for brightness and stays unchanged: {}",
                    LogSanitizer.sanitize(url), LogSanitizer.sanitize(unreadable.getMessage()));
            return upload(url);
        }
    }

    static String fit(int length, int... limits) {
        String[] sizes = limits.length == 3 ? new String[] {"fit-xl", "fit-l", "fit-m", "fit-s"} : new String[] {"fit-l", "fit-m", "fit-s"};
        for (int i = 0; i < limits.length; i++) {
            if (length <= limits[i]) return sizes[i];
        }
        return sizes[sizes.length - 1];
    }

    private static String text(Object value) {
        return value == null || value.toString().isBlank() ? MISSING : value.toString();
    }

    private static TrailerScene scene(String name, int index, java.time.Duration length, List<String> layers,
                                      Map<String, Object> common, Map<String, Object> own) {
        var vars = new HashMap<>(common);
        vars.putAll(own);
        return new TrailerScene(name, index, length, layers, vars);
    }

    private String upload(GalleryImage image) {
        return upload(image.getImagePath());
    }

    private String upload(String url) {
        if (url == null) return null;
        try {
            byte[] data = Files.readAllBytes(files.resolve(url));
            var format = ImageContent.detect(data);
            if (format == null) return null;
            return "data:" + format.mediaType() + ";base64," + Base64.getEncoder().encodeToString(data);
        } catch (IOException | IllegalArgumentException unreadable) {
            return null;
        }
    }

    private static String classpath(String location, String mime) {
        try (InputStream in = TrailerSceneModel.class.getClassLoader().getResourceAsStream(location)) {
            if (in == null) throw new IllegalStateException("Missing classpath resource " + location);
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
