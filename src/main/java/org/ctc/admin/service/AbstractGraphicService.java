package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.BracketSeeds;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.StandingsService;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.StringTemplateResolver;

@Slf4j
public abstract class AbstractGraphicService {

	protected static final String FONT_CLASSPATH = "static/admin/fonts/ConthraxSb.woff2";
	protected static final String CTC_LOGO_CLASSPATH = "static/admin/img/ctc-logo-white.png";

	/** Driver rows per team on lineup and result graphics. */
	protected static int teamDrivers(Race race) {
		return race.getMatchday().getSeason().getLineupSize();
	}

	protected final TemplateEngine templateEngine;
	protected final Path uploadDir;

	protected AbstractGraphicService(TemplateEngine templateEngine, String uploadDir) {
		this.templateEngine = templateEngine;
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
	}

    protected org.ctc.domain.picks.RenderedPickGraphic publicationGraphic(Context context,
            String customFilename, String builtinSource, java.util.Set<org.ctc.domain.model.PickDisclosureField> builtinFields) throws IOException {
        Path custom = uploadDir.resolve(customFilename);
        boolean known = !Files.exists(custom);
        String source = known ? builtinSource : Files.readString(custom);
        String html = processStringTemplate(source, context);
        Path temporary = Files.createTempFile("ctc-pick-publication-", ".png");
        try {
            renderScreenshot(html, temporary);
            return new org.ctc.domain.picks.RenderedPickGraphic(Files.readAllBytes(temporary),
                    org.ctc.domain.model.PickPublicationAttempt.manifestHash(source), known ? builtinFields : java.util.Set.of());
        } finally { Files.deleteIfExists(temporary); }
    }

	private static final Pattern NUMBERED_LABEL = Pattern.compile("(.*?)\\s*- (?:Race|Leg) (\\d{1,3})");

	/** A race header in two parts: "MD 1 · Group 1" and "Race 2", which is null for the only race of a pairing. */
	record RaceHeader(String matchday, String race) {
	}

	/** The number of an automatic playoff label such as "Final - Race 1" moves into the second part. */
	static RaceHeader raceHeader(Race race, String groupName) {
		var matchday = race.getMatchday();
		var numbered = NUMBERED_LABEL.matcher(matchday.getLabel());
		if (race.getPlayoffMatchup() != null && numbered.matches()) {
			return new RaceHeader(numbered.group(1), RaceNumbering.label(race, Integer.parseInt(numbered.group(2))));
		}
		return new RaceHeader(matchday.labelWithGroup(groupName), RaceNumbering.label(race));
	}

	/** The number of a team beside its card with its text: the seed "#9" in a bracket, else the table position "P9"; 0 and empty without one. */
	record Position(int number, String label) {
	}

	static Position position(Race race, Team team, StandingsService standings, Map<UUID, Integer> seeds) {
		if (race.getMatchday().getPhase().isBracket()) {
			int seed = seeds.getOrDefault(team.getId(), 0);
			return new Position(seed, BracketSeeds.label(seed));
		}
		int place = standings.positionBefore(race, team);
		return new Position(place, place > 0 ? "P" + place : "");
	}

	/** "MD 1 · Group 1 · Race 2" */
	static String matchdayContext(Race race, String groupName) {
		var header = raceHeader(race, groupName);
		return header.race() == null ? header.matchday() : header.matchday() + " · " + header.race();
	}

	static String matchdayContext(Match match, String groupName) {
		return match.getMatchday().labelWithGroup(groupName);
	}

	protected void renderScreenshot(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1920, 1080, false, outputFile);
	}

	/** Renders a 1080×1350 (4:5) social media portrait. */
	protected void renderPortraitScreenshot(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1080, 1350, false, outputFile);
	}

	protected void renderScreenshotTransparent(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1920, 1080, true, outputFile);
	}

	protected String encodeCardBase64(String cardUrl) {
		if (cardUrl == null || !cardUrl.startsWith("/uploads/")) {
			return null;
		}
		try {
			Path cardFile = uploadDir.resolve(cardUrl.substring("/uploads/".length())).normalize();
			if (!cardFile.startsWith(uploadDir)) {
				return null;
			}
			if (Files.exists(cardFile)) {
				byte[] bytes = Files.readAllBytes(cardFile);
				var format = ImageContent.detect(bytes);
				String mimeType = format != null ? format.mediaType() : "image/png";
				return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
			}
		} catch (IOException e) {
			log.warn("Failed to encode card: {}", cardUrl, e);
		}
		return null;
	}

	protected String encodeClasspathResource(String classpathLocation, String mimeType) {
		try {
			var resource = new ClassPathResource(classpathLocation);
			if (resource.exists()) {
				try (var is = resource.getInputStream()) {
					byte[] bytes = is.readAllBytes();
					return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
				}
			}
		} catch (IOException e) {
			log.warn("Failed to encode classpath resource: {}", classpathLocation, e);
		}
		return null;
	}

	protected String processStringTemplate(String template, Context ctx) {
		var engine = new SpringTemplateEngine();
		var resolver = new StringTemplateResolver();
		resolver.setTemplateMode(TemplateMode.HTML);
		engine.setTemplateResolver(resolver);
		return engine.process(template, ctx);
	}
}
