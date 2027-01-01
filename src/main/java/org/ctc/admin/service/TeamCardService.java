package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.PlayoffMatchup;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.MatchRepository;
import org.ctc.domain.repository.RaceRepository;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.ImageContent;
import org.ctc.domain.service.MatchdayFigures;
import org.ctc.domain.service.PowerRankingService;
import org.ctc.domain.service.SeasonPhaseService;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
	private static final String CTC_LOGO_CLASSPATH = "static/admin/img/ctc-logo-white.png";
	private static final String CUSTOM_TEMPLATE_FILE = "team-card-template.html";

	private static final java.util.regex.Pattern HEX_COLOR = java.util.regex.Pattern.compile("(?i)#[0-9a-f]{6}");
	private static final double ACCENT_VISIBILITY_FLOOR = 28;
	private static final double DARK_TEXT_THRESHOLD = 140;
	private static final double READABLE_ON_BLACK = 60;
	private static final String DEFAULT_PRIMARY = "#333333";

	private final TemplateEngine templateEngine;
	private final StandingsService standingsService;
	private final SeasonPhaseService seasonPhaseService;
	private final SeasonTeamRepository seasonTeamRepository;
	private final RaceRepository races;
	private final MatchRepository matches;
	private final TeamCardRenderer renderer;
	private final PowerRankingService powerRankings;
	private final MatchdayFigures matchdayFigures;
	private final TransactionTemplate readOnly;
	private final Path uploadDir;
	private final RenderedCards renderedCards = new RenderedCards();
	private final ReentrantLock rendering = new ReentrantLock();

	public TeamCardService(TemplateEngine templateEngine,
	                       StandingsService standingsService,
	                       SeasonPhaseService seasonPhaseService,
	                       SeasonTeamRepository seasonTeamRepository,
	                       RaceRepository races,
	                       MatchRepository matches,
	                       TeamCardRenderer renderer,
	                       PowerRankingService powerRankings,
	                       MatchdayFigures matchdayFigures,
	                       PlatformTransactionManager transactions,
	                       @Value("${app.upload-dir:uploads}") String uploadDir) {
		this.templateEngine = templateEngine;
		this.standingsService = standingsService;
		this.seasonPhaseService = seasonPhaseService;
		this.seasonTeamRepository = seasonTeamRepository;
		this.races = races;
		this.matches = matches;
		this.renderer = renderer;
		this.powerRankings = powerRankings;
		this.matchdayFigures = matchdayFigures;
		this.readOnly = new TransactionTemplate(transactions);
		this.readOnly.setReadOnly(true);
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
	}

	/** The cards of both teams as data URIs. */
	public record CardPair(String home, String away) {}

	/** Both cards with the figures the teams had when the matchday started. */
	public CardPair cardsBefore(Race race) throws IOException {
		return cards(race.getMatchday(), race.getPlayoffMatchup(), race.getHomeTeam(), race.getAwayTeam(), false);
	}

	/** Both cards with the figures including the matchday. */
	public CardPair cardsAfter(Race race) throws IOException {
		return cards(race.getMatchday(), race.getPlayoffMatchup(), race.getHomeTeam(), race.getAwayTeam(), true);
	}

	/** Like {@link #cardsAfter(Race)} for a whole match. */
	public CardPair cardsAfterMatch(Match match) throws IOException {
		return cards(match.getMatchday(), matchup(match), match.getHomeTeam(), match.getAwayTeam(), true);
	}

	private CardPair cards(Matchday matchday, PlayoffMatchup matchup, Team home, Team away, boolean includingMatchday) throws IOException {
		var figures = matchdayFigures.at(matchday, matchup, includingMatchday);
		return new CardPair(cardImage(matchday, home, figures), cardImage(matchday, away, figures));
	}

	/** The matchup of an imported match, whose races carry both links. */
	private static PlayoffMatchup matchup(Match match) {
		return match.getRaces().stream().map(Race::getPlayoffMatchup).filter(Objects::nonNull).findFirst().orElse(null);
	}

	private String cardImage(Matchday matchday, Team team, MatchdayFigures.Figures figures) throws IOException {
		return "data:image/png;base64," + Base64.getEncoder().encodeToString(rendered(matchdayCardHtml(matchday, team, figures)));
	}

	private String matchdayCardHtml(Matchday matchday, Team team, MatchdayFigures.Figures figures) throws IOException {
		var seasonTeam = seasonTeamRepository.findBySeasonIdAndTeamId(matchday.getSeason().getId(), team.getId())
				.filter(this::cardExists)
				.orElseThrow(() -> new IllegalStateException("Team card not found for " + team.getShortName()));
		return matchdayCardHtml(seasonTeam, matchday, figures);
	}

	/** Points, record and rating are always those of the same moment; in a bracket the stored seed takes the place of the points. */
	private String matchdayCardHtml(SeasonTeam seasonTeam, Matchday matchday, MatchdayFigures.Figures figures) throws IOException {
		var team = seasonTeam.getTeam();
		return cardHtml(seasonTeam, figures.standing(team).orElse(null), powerRankings.ratingAt(seasonTeam, matchday, figures.including()),
				figures.bracket(), figures.seed(team));
	}

	/** The card with the figures the team had when the matchday started; nothing is stored. */
	public byte[] cardBefore(SeasonTeam seasonTeam, Matchday matchday) throws IOException {
		return rendered(matchdayCardHtml(seasonTeam, matchday, matchdayFigures.at(matchday, null, false)));
	}

	/** Like {@link #cardBefore} for one match of the matchday. */
	public byte[] cardBeforeMatch(SeasonTeam seasonTeam, Match match) throws IOException {
		return rendered(matchdayCardHtml(seasonTeam, match.getMatchday(), matchdayFigures.at(match.getMatchday(), matchup(match), false)));
	}

	/** Renders one card at a time, because every rendering starts a browser of its own; a finished card waits for nobody. */
	private byte[] rendered(String html) throws IOException {
		String key = sha256(html);
		byte[] png = renderedCards.get(key);
		if (png != null) return png;
		rendering.lock();
		try {
			png = renderedCards.get(key);
			if (png == null) {
				png = renderer.render(html);
				renderedCards.put(key, png);
			}
			return png;
		} finally {
			rendering.unlock();
		}
	}

	/** Renders the cards the graphics of these races show, see {@link #renderAhead(Callable)}. */
	public void renderAhead(Collection<UUID> raceIds, boolean includingMatchday) {
		renderAhead(() -> {
			var cards = new LinkedHashSet<String>();
			for (var id : raceIds) {
				var race = races.findById(id).orElse(null);
				if (race == null || race.getHomeTeam() == null || race.getAwayTeam() == null) continue;
				var figures = matchdayFigures.at(race.getMatchday(), race.getPlayoffMatchup(), includingMatchday);
				for (var team : List.of(race.getHomeTeam(), race.getAwayTeam())) {
					cards.add(matchdayCardHtml(race.getMatchday(), team, figures));
				}
			}
			return cards;
		});
	}

	/** Renders the cards both teams had before the match, and the stored card of a team without one. */
	public void renderAheadForMatch(UUID matchId) {
		renderAhead(() -> {
			var cards = new LinkedHashSet<String>();
			var match = matches.findById(matchId).orElse(null);
			if (match == null || !match.hasTwoTeams()) return cards;
			var matchday = match.getMatchday();
			var figures = matchdayFigures.at(matchday, matchup(match), false);
			for (var team : List.of(match.getHomeTeam(), match.getAwayTeam())) {
				var seasonTeam = seasonTeamRepository.findBySeasonIdAndTeamId(matchday.getSeason().getId(), team.getId()).orElse(null);
				if (seasonTeam == null) continue;
				cards.add(matchdayCardHtml(seasonTeam, matchday, figures));
				if (!cardExists(seasonTeam)) cards.add(currentCardHtml(seasonTeam));
			}
			return cards;
		});
	}

	/**
	 * Fills the card cache before the caller opens a transaction or takes a lock, so its graphics find the cards ready.
	 * The data is read in a thread and session of its own, because the caller must load it after its lock. A failure is
	 * left to the graphic itself, which reports it.
	 */
	private void renderAhead(Callable<Set<String>> read) {
		try {
			var cards = CompletableFuture.supplyAsync(() -> readOnly.execute(status -> {
				try {
					return read.call();
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
			}), Thread::startVirtualThread).join();
			for (var html : cards) rendered(html);
		} catch (IOException | RuntimeException e) {
			log.debug("Team cards were not rendered ahead: {}", e.toString());
		}
	}

	private static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private String currentCardHtml(SeasonTeam seasonTeam) throws IOException {
		var regularPhase = seasonPhaseService.findRegularPhase(seasonTeam.getSeason().getId());
		return cardHtml(seasonTeam, standingsService.standingsSoFar(regularPhase.getId(), null).stream()
				.filter(standing -> standing.getTeam().getId().equals(seasonTeam.getTeam().getId()))
				.findFirst().orElse(null), powerRankings.currentRatings(seasonTeam.getSeason()).get(seasonTeam.getId()), false, null);
	}

	public String generateCard(SeasonTeam seasonTeam) throws IOException {
		String html = currentCardHtml(seasonTeam);

		Path outputFile = cardFile(seasonTeam);
		// NP: uploadDir is an absolute configured path; storagePath is always non-empty —
		// outputFile is never a root path, so getParent() is guaranteed non-null.
		// See config/spotbugs-exclude.xml TeamCardService NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE entry.
		Files.createDirectories(outputFile.getParent());

		SandboxedHtmlRenderer.replace(outputFile, rendered(html));

		log.info("Generated team card: {}", outputFile);
		return getCardPath(seasonTeam);
	}

	/** Stores the card and, for {@code /stats team}, its design without name and figures; both are rendered before a file changes. */
	public String generateWithStatsBackground(SeasonTeam seasonTeam) throws IOException {
		byte[] card = rendered(currentCardHtml(seasonTeam));
		byte[] background = hasStatsBackground(seasonTeam) ? rendered(statsBackgroundHtml(seasonTeam)) : null;
		store(cardFile(seasonTeam), card);
		if (background != null) store(statsBackgroundFile(seasonTeam), background);
		log.info("Generated team card of season team {}", seasonTeam.getId());
		return getCardPath(seasonTeam);
	}

	private static void store(Path file, byte[] png) throws IOException {
		Files.createDirectories(file.resolveSibling(""));
		SandboxedHtmlRenderer.replace(file, png);
	}

	private String statsBackgroundHtml(SeasonTeam seasonTeam) {
		var ctx = new Context();
		addDesign(ctx, seasonTeam);
		String primary = Objects.requireNonNullElse(seasonTeam.getEffectivePrimaryColor(), DEFAULT_PRIMARY);
		String accent = computeAccentVisColor(seasonTeam.getEffectiveAccentColor(), primary);
		ctx.setVariable("primaryColor", primary);
		ctx.setVariable("accentVisColor", perceivedBrightness255(accent) < READABLE_ON_BLACK ? "#ffffff" : accent);
		ctx.setVariable("ctcLogoBase64", encodeResource(CTC_LOGO_CLASSPATH, "image/png"));
		return templateEngine.process("admin/team-stats-card-render", ctx);
	}

	private String cardHtml(SeasonTeam seasonTeam, TeamStanding teamStanding, Integer rating, boolean bracket, Integer seed) throws IOException {
		var team = seasonTeam.getTeam();
		var ctx = new Context();
		addDesign(ctx, seasonTeam);
		ctx.setVariable("teamName", team.getName());
		ctx.setVariable("shortName", team.getShortName());
		ctx.setVariable("rating", rating);
		ctx.setVariable("points", teamStanding != null ? teamStanding.getPoints() : 0);
		ctx.setVariable("record", teamStanding != null ? teamStanding.getMatchRecord() : "0 - 0 - 0");
		ctx.setVariable("bracket", bracket);
		ctx.setVariable("seed", seed);
		return renderTemplate(ctx);
	}

	private void addDesign(Context ctx, SeasonTeam seasonTeam) {
		String primaryColor = seasonTeam.getEffectivePrimaryColor();
		String secondaryColor = seasonTeam.getEffectiveSecondaryColor();
		String accentColor = seasonTeam.getEffectiveAccentColor();

		ctx.setVariable("primaryColor", primaryColor);
		ctx.setVariable("secondaryColor", secondaryColor);
		ctx.setVariable("accentColor", accentColor);
		ctx.setVariable("gradientColor", computeGradientColor(primaryColor, secondaryColor, accentColor));
		ctx.setVariable("accentVisColor", computeAccentVisColor(accentColor, primaryColor));
		ctx.setVariable("onPrimaryColor", contrastColor(primaryColor));
		ctx.setVariable("logoBase64", encodeLogoBase64(seasonTeam.getEffectiveLogoUrl()));
		ctx.setVariable("fontBase64", encodeResource(FONT_CLASSPATH, "font/woff2"));
	}

	public List<String> generateAllCards(Season season) throws IOException {
		var paths = new ArrayList<String>();
		for (var seasonTeam : teamsWithCard(season)) {
			paths.add(generateWithStatsBackground(seasonTeam));
		}
		return paths;
	}

	/** The season's teams without the parents whose sub-teams take part themselves. */
	static List<SeasonTeam> teamsWithCard(Season season) {
		var seasonTeamIds = season.getSeasonTeams().stream()
				.map(st -> st.getTeam().getId())
				.collect(java.util.stream.Collectors.toSet());
		return season.getSeasonTeams().stream()
				.filter(st -> st.getTeam().getSubTeams().stream().noneMatch(sub -> seasonTeamIds.contains(sub.getId())))
				.toList();
	}

	public String getCardPath(SeasonTeam seasonTeam) {
		return "/uploads/team-cards/" + seasonTeam.getSeason().getId() + "/"
				+ fileName(seasonTeam) + ".png";
	}

	public boolean cardExists(SeasonTeam seasonTeam) {
		return Files.exists(cardFile(seasonTeam));
	}

	Path cardFile(SeasonTeam seasonTeam) {
		return uploadDir.resolve(getCardStoragePath(seasonTeam));
	}

	Path statsBackgroundFile(SeasonTeam seasonTeam) {
		return cardFile(seasonTeam).resolveSibling("stats").resolve(fileName(seasonTeam) + ".png");
	}

	/** Whether {@code /stats team} has to answer without a card until the team's card is generated again. */
	public boolean lacksStatsBackground(SeasonTeam seasonTeam) {
		return hasStatsBackground(seasonTeam) && !Files.exists(statsBackgroundFile(seasonTeam));
	}

	/** Not a replaced team or the parent of a sub-team that takes part, because its file name can be that of the other one. */
	private static boolean hasStatsBackground(SeasonTeam seasonTeam) {
		return !seasonTeam.isReplaced() && teamsWithCard(seasonTeam.getSeason()).contains(seasonTeam);
	}

	private String getCardStoragePath(SeasonTeam seasonTeam) {
		return "team-cards/" + seasonTeam.getSeason().getId() + "/"
				+ fileName(seasonTeam) + ".png";
	}

	/** The short name of the team without characters that a path or a download header could misread. */
	public static String fileName(SeasonTeam seasonTeam) {
		return sanitizeFilename(seasonTeam.getTeam().getShortName());
	}

	private static String sanitizeFilename(String name) {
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
				var format = ImageContent.detect(bytes);
				String mimeType = format != null ? format.mediaType() : Files.probeContentType(logoFile);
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

	private String encodeResource(String classpath, String mediaType) {
		try {
			var resource = new ClassPathResource(classpath);
			if (resource.exists()) {
				try (var is = resource.getInputStream()) {
					return "data:" + mediaType + ";base64," + Base64.getEncoder().encodeToString(is.readAllBytes());
				}
			}
		} catch (IOException e) {
			log.warn("Failed to encode {}", classpath, e);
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

	@Override
	public List<String> seedVariables() {
		return List.of("bracket", "seed");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}

	/** The last rendered cards by the hash of their complete HTML, because every graphic of a matchday shows the same ones. */
	private static final class RenderedCards {
		private static final int LIMIT = 48;
		private final Map<String, byte[]> images = new LinkedHashMap<>(LIMIT, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
				return size() > LIMIT;
			}
		};

		synchronized byte[] get(String key) {
			return images.get(key);
		}

		synchronized void put(String key, byte[] png) {
			images.put(key, png);
		}
	}
}
