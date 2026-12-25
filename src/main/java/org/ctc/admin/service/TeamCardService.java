package org.ctc.admin.service;

import com.microsoft.playwright.PlaywrightException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.StringTemplateResolver;

@Slf4j
@Service
public class TeamCardService implements TemplateManageable {

	private static final String FONT_CLASSPATH = "static/admin/fonts/ConthraxSb.woff2";
	private static final String DEFAULT_TEMPLATE = "templates/admin/team-card-render.html";
	private static final String CUSTOM_TEMPLATE_FILE = "team-card-template.html";

	private static final java.util.regex.Pattern HEX_COLOR = java.util.regex.Pattern.compile("(?i)#[0-9a-f]{6}");
	private static final double ACCENT_VISIBILITY_FLOOR = 28;
	private static final double DARK_TEXT_THRESHOLD = 140;

	private final TemplateEngine templateEngine;
	private final StandingsService standingsService;
	private final SeasonPhaseService seasonPhaseService;
	private final SeasonTeamRepository seasonTeamRepository;
	private final Path uploadDir;
	private final RenderedCards renderedCards = new RenderedCards();

	public TeamCardService(TemplateEngine templateEngine,
	                       StandingsService standingsService,
	                       SeasonPhaseService seasonPhaseService,
	                       SeasonTeamRepository seasonTeamRepository,
	                       @Value("${app.upload-dir:uploads}") String uploadDir) {
		this.templateEngine = templateEngine;
		this.standingsService = standingsService;
		this.seasonPhaseService = seasonPhaseService;
		this.seasonTeamRepository = seasonTeamRepository;
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
	}

	/** The cards of both teams as data URIs. */
	public record CardPair(String home, String away) {}

	/** Both cards with the figures the teams had when the matchday started. */
	public CardPair cardsBefore(Matchday matchday, Team home, Team away) throws IOException {
		return new CardPair(cardImage(matchday, home, false), cardImage(matchday, away, false));
	}

	/** Both cards with the figures including the matchday. */
	public CardPair cardsAfter(Matchday matchday, Team home, Team away) throws IOException {
		return new CardPair(cardImage(matchday, home, true), cardImage(matchday, away, true));
	}

	private String cardImage(Matchday matchday, Team team, boolean includingMatchday) throws IOException {
		var seasonTeam = seasonTeamRepository.findBySeasonIdAndTeamId(matchday.getSeason().getId(), team.getId())
				.filter(this::cardExists)
				.orElseThrow(() -> new IllegalStateException("Team card not found for " + team.getShortName()));
		String html = cardHtml(seasonTeam, standingsService.standingAt(matchday, team, includingMatchday).orElse(null));
		byte[] png = renderedCards.get(html);
		if (png == null) {
			png = renderCard(html);
			renderedCards.put(html, png);
		}
		return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
	}

	byte[] renderCard(String html) throws IOException {
		Path temporary = Files.createTempFile("team-card-", ".png");
		try {
			renderCardScreenshotWithRetry(html, temporary);
			return Files.readAllBytes(temporary);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	public String generateCard(SeasonTeam seasonTeam) throws IOException {
		var regularPhase = seasonPhaseService.findRegularPhase(seasonTeam.getSeason().getId());
		var teamStanding = standingsService.standingsSoFar(regularPhase.getId(), null).stream()
				.filter(standing -> standing.getTeam().getId().equals(seasonTeam.getTeam().getId()))
				.findFirst().orElse(null);
		String html = cardHtml(seasonTeam, teamStanding);

		Path outputFile = uploadDir.resolve(getCardStoragePath(seasonTeam));
		// NP: uploadDir is an absolute configured path; storagePath is always non-empty —
		// outputFile is never a root path, so getParent() is guaranteed non-null.
		// See config/spotbugs-exclude.xml TeamCardService NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE entry.
		Files.createDirectories(outputFile.getParent());

		renderCardScreenshotWithRetry(html, outputFile);

		log.info("Generated team card: {}", outputFile);
		return getCardPath(seasonTeam);
	}

	private String cardHtml(SeasonTeam seasonTeam, TeamStanding teamStanding) throws IOException {
		var team = seasonTeam.getTeam();
		String logoBase64 = encodeLogoBase64(seasonTeam.getEffectiveLogoUrl());
		String fontBase64 = encodeFontBase64();

		String subTeamLabel = null;
		if (team.isSubTeam()) {
			String parentShort = team.getParentTeam().getShortName();
			String teamShort = team.getShortName();
			subTeamLabel = teamShort.replace(parentShort, "").trim();
			if (subTeamLabel.isEmpty()) {
				subTeamLabel = null;
			}
		}

		var ctx = new Context();
		ctx.setVariable("teamName", team.isSubTeam() ? team.getParentTeam().getName() : team.getName());
		ctx.setVariable("subTeamLabel", subTeamLabel);
		ctx.setVariable("rating", seasonTeam.getRating());
		ctx.setVariable("points", teamStanding != null ? teamStanding.getPoints() : 0);
		ctx.setVariable("record", teamStanding != null ? teamStanding.getMatchRecord() : "0 - 0 - 0");
		String primaryColor = seasonTeam.getEffectivePrimaryColor();
		String secondaryColor = seasonTeam.getEffectiveSecondaryColor();
		String accentColor = seasonTeam.getEffectiveAccentColor();

		ctx.setVariable("primaryColor", primaryColor);
		ctx.setVariable("secondaryColor", secondaryColor);
		ctx.setVariable("accentColor", accentColor);
		ctx.setVariable("gradientColor", computeGradientColor(primaryColor, secondaryColor, accentColor));
		ctx.setVariable("accentVisColor", computeAccentVisColor(accentColor, primaryColor));
		ctx.setVariable("onPrimaryColor", contrastColor(primaryColor));
		ctx.setVariable("logoBase64", logoBase64);
		ctx.setVariable("fontBase64", fontBase64);

		return renderTemplate(ctx);
	}

	// Resource-race defense: under heavy parallel-fork load, Chromium occasionally aborts the
	// screenshot capture with "Protocol error (Page.captureScreenshot): Unable to capture screenshot".
	// The root mitigation lives in surefire/failsafe (DevDataSeeder skipped via
	// app.seed-on-startup=false); this retry is the safety-net for the remaining tail.
	private void renderCardScreenshotWithRetry(String html, Path outputFile) {
		try {
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		} catch (PlaywrightException e) {
			if (!isChromiumCaptureRace(e)) {
				throw e;
			}
			log.warn("Chromium capture-screenshot race on first attempt ({}) — retrying after 500ms",
					e.getMessage().lines().findFirst().orElse(""));
			try {
				Thread.sleep(500);
			} catch (InterruptedException ie) {
				Thread.currentThread().interrupt();
				throw e;
			}
			SandboxedHtmlRenderer.screenshot(html, 1080, 1920, false, outputFile);
		}
	}

	private static boolean isChromiumCaptureRace(PlaywrightException e) {
		String msg = e.getMessage();
		return msg != null && msg.contains("Protocol error (Page.captureScreenshot)");
	}

	public List<String> generateAllCards(Season season) throws IOException {
		var seasonTeamIds = season.getSeasonTeams().stream()
				.map(st -> st.getTeam().getId())
				.collect(java.util.stream.Collectors.toSet());

		var paths = new ArrayList<String>();
		for (var seasonTeam : season.getSeasonTeams()) {
			var team = seasonTeam.getTeam();
			boolean hasSubTeamsInSeason = team.getSubTeams().stream()
					.anyMatch(sub -> seasonTeamIds.contains(sub.getId()));
			if (!hasSubTeamsInSeason) {
				paths.add(generateCard(seasonTeam));
			}
		}
		return paths;
	}

	public String getCardPath(SeasonTeam seasonTeam) {
		return "/uploads/team-cards/" + seasonTeam.getSeason().getId() + "/"
				+ sanitizeFilename(seasonTeam.getTeam().getShortName()) + ".png";
	}

	public boolean cardExists(SeasonTeam seasonTeam) {
		return Files.exists(uploadDir.resolve(getCardStoragePath(seasonTeam)));
	}

	private String getCardStoragePath(SeasonTeam seasonTeam) {
		return "team-cards/" + seasonTeam.getSeason().getId() + "/"
				+ sanitizeFilename(seasonTeam.getTeam().getShortName()) + ".png";
	}

	private String sanitizeFilename(String name) {
		return name.replaceAll("[^a-zA-Z0-9._-]", "_");
	}

	String computeGradientColor(String primary, String secondary, String accent) {
		String darkest = primary;
		double darkestBrightness = perceivedBrightness255(primary);
		for (String color : new String[]{secondary, accent}) {
			if (color != null) {
				double brightness = perceivedBrightness255(color);
				if (brightness < darkestBrightness) {
					darkestBrightness = brightness;
					darkest = color;
				}
			}
		}
		return darkest != null ? darkest : "#111111";
	}

	String computeAccentVisColor(String accent, String primary) {
		if (accent == null || perceivedBrightness255(accent) < ACCENT_VISIBILITY_FLOOR) {
			return primary;
		}
		return accent;
	}

	String contrastColor(String hex) {
		return perceivedBrightness255(hex) > DARK_TEXT_THRESHOLD ? "#0b0b10" : "#ffffff";
	}

	// Un-normalized 0-255 weighted channel sum (NOT gamma-corrected WCAG luminance);
	// unparseable input keeps the same fallback the old length-only guard produced.
	private double perceivedBrightness255(String hex) {
		if (hex == null || !HEX_COLOR.matcher(hex).matches()) {
			return 1.0;
		}
		int r = Integer.parseInt(hex.substring(1, 3), 16);
		int g = Integer.parseInt(hex.substring(3, 5), 16);
		int b = Integer.parseInt(hex.substring(5, 7), 16);
		return 0.2126 * r + 0.7152 * g + 0.0722 * b;
	}

	private String encodeLogoBase64(String logoUrl) {
		if (logoUrl == null || !logoUrl.startsWith("/uploads/")) {
			return null;
		}
		try {
			Path logoFile = uploadDir.resolve(logoUrl.substring("/uploads/".length())).normalize();
			if (!logoFile.startsWith(uploadDir)) {
				log.warn("Path traversal attempt in logo URL: {}", logoUrl);
				return null;
			}
			if (Files.exists(logoFile)) {
				byte[] bytes = Files.readAllBytes(logoFile);
				String mimeType = Files.probeContentType(logoFile);
				if (mimeType == null) {
					mimeType = "image/png";
				}
				return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
			}
		} catch (IOException e) {
			log.warn("Failed to encode logo: {}", logoUrl, e);
		}
		return null;
	}

	private String encodeFontBase64() {
		try {
			var resource = new ClassPathResource(FONT_CLASSPATH);
			if (resource.exists()) {
				try (var is = resource.getInputStream()) {
					byte[] bytes = is.readAllBytes();
					return "data:font/woff2;base64," + Base64.getEncoder().encodeToString(bytes);
				}
			}
		} catch (IOException e) {
			log.warn("Failed to encode font", e);
		}
		return null;
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process("admin/team-card-render", ctx);
	}

	private String processStringTemplate(String template, Context ctx) {
		var engine = new SpringTemplateEngine();
		var resolver = new StringTemplateResolver();
		resolver.setTemplateMode(TemplateMode.HTML);
		engine.setTemplateResolver(resolver);
		return engine.process(template, ctx);
	}

	public String loadTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			return Files.readString(customTemplate);
		}
		return loadDefaultTemplate();
	}

	public String loadDefaultTemplate() throws IOException {
		var resource = new ClassPathResource(DEFAULT_TEMPLATE);
		try (var is = resource.getInputStream()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	public void saveTemplate(String content) throws IOException {
		Files.createDirectories(uploadDir);
		Files.writeString(uploadDir.resolve(CUSTOM_TEMPLATE_FILE), content);
		log.info("Saved custom team card template");
	}

	public void resetTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		Files.deleteIfExists(customTemplate);
		log.info("Reset team card template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}

	/** The last rendered cards by their complete HTML, because every graphic of a matchday shows the same ones. */
	private static final class RenderedCards {
		private static final int LIMIT = 24;
		private final Map<String, byte[]> images = new LinkedHashMap<>(LIMIT, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
				return size() > LIMIT;
			}
		};

		synchronized byte[] get(String html) {
			return images.get(html);
		}

		synchronized void put(String html, byte[] png) {
			images.put(html, png);
		}
	}
}
