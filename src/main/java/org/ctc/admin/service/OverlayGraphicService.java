package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.BracketSeeds;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class OverlayGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final Pattern COUNTED_MATCH = Pattern.compile("Places \\d{1,3}-\\d{1,3} - Match \\d{1,3}");
	private static final String DEFAULT_TEMPLATE = "templates/admin/overlay-render.html";
	private static final String CUSTOM_TEMPLATE_FILE = "overlay-template.html";
	private static final String COMMENTATOR_CLASSPATH = "static/admin/img/commentator.png";
	private static final String VS_BADGE_CLASSPATH = "static/admin/img/vs-badge.svg";

	private final StandingsService standingsService;
	private final SeasonTeamRepository seasonTeamRepository;
	private final BracketSeeds bracketSeeds;

	public OverlayGraphicService(TemplateEngine templateEngine,
	                             StandingsService standingsService,
	                             SeasonTeamRepository seasonTeamRepository,
	                             BracketSeeds bracketSeeds,
	                             @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
		this.seasonTeamRepository = seasonTeamRepository;
		this.bracketSeeds = bracketSeeds;
	}

	public String generateOverlay(Race race) throws IOException {
		if (race.getHomeTeam() == null || race.getAwayTeam() == null) {
			throw new IllegalStateException("Race has no teams assigned");
		}

		var homeTeam = race.getHomeTeam();
		var awayTeam = race.getAwayTeam();
		var season = race.getMatchday().getSeason();

		Map<UUID, SeasonTeam> seasonTeamMap = new HashMap<>();
		for (var st : seasonTeamRepository.findBySeasonId(season.getId())) {
			seasonTeamMap.put(st.getTeam().getId(), st);
		}

		var matchday = race.getMatchday();
		boolean bracket = matchday.getPhase().isBracket();
		var seeds = bracketSeeds.of(matchday);
		var records = bracket ? Map.<UUID, String>of() : recordLines(matchday);
		var homeSt = seasonTeamMap.get(homeTeam.getId());
		var awaySt = seasonTeamMap.get(awayTeam.getId());

		var ctx = new Context();
		ctx.setVariable("homeTeamName", homeTeam.getName());
		ctx.setVariable("homeTeamNameHtml", formatTeamNameHtml(homeTeam.getName()));
		ctx.setVariable("homeTeamShortName", homeTeam.getShortName());
		ctx.setVariable("homeLogoBase64", encodeLogoBase64(homeTeam, homeSt));
		ctx.setVariable("homePrimaryColor", homeSt != null ? homeSt.getEffectivePrimaryColor() : homeTeam.getPrimaryColor());
		ctx.setVariable("homeSecondaryColor", homeSt != null ? homeSt.getEffectiveSecondaryColor() : homeTeam.getSecondaryColor());
		ctx.setVariable("homeTeamLine", bracket ? seedLine(seeds.get(homeTeam.getId())) : records.get(season.activeTeam(homeTeam).getId()));
		ctx.setVariable("awayTeamName", awayTeam.getName());
		ctx.setVariable("awayTeamNameHtml", formatTeamNameHtml(awayTeam.getName()));
		ctx.setVariable("awayTeamShortName", awayTeam.getShortName());
		ctx.setVariable("awayLogoBase64", encodeLogoBase64(awayTeam, awaySt));
		ctx.setVariable("awayPrimaryColor", awaySt != null ? awaySt.getEffectivePrimaryColor() : awayTeam.getPrimaryColor());
		ctx.setVariable("awaySecondaryColor", awaySt != null ? awaySt.getEffectiveSecondaryColor() : awayTeam.getSecondaryColor());
		ctx.setVariable("awayTeamLine", bracket ? seedLine(seeds.get(awayTeam.getId())) : records.get(season.activeTeam(awayTeam).getId()));
		// Saved custom templates still read the former names.
		ctx.setVariable("homeRecord", ctx.getVariable("homeTeamLine"));
		ctx.setVariable("awayRecord", ctx.getVariable("awayTeamLine"));
		ctx.setVariable("seasonYear", String.valueOf(season.getYear()));
		ctx.setVariable("matchdayName", race.getMatchday().getLabel());
		var header = raceHeader(race, standingsService.groupNameOf(race));
		ctx.setVariable("matchdayTitle", header.matchday());
		ctx.setVariable("raceNumber", header.race());
		ctx.setVariable("matchdayTitleClass", titleClass(header));
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
		ctx.setVariable("vsBadgeBase64", encodeClasspathResource(VS_BADGE_CLASSPATH, "image/svg+xml"));
		ctx.setVariable("commentatorBase64", encodeClasspathResource(COMMENTATOR_CLASSPATH, "image/png"));
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));

		String html = renderTemplate(ctx);

		Path raceDir = uploadDir.resolve("races").resolve(race.getId().toString());
		Files.createDirectories(raceDir);
		Path outputFile = raceDir.resolve("overlay.png");

		renderScreenshotTransparent(html, outputFile);

		log.info("Generated overlay graphic: {}", outputFile);
		return "/uploads/races/" + race.getId() + "/overlay.png";
	}

	/** The records of the table with which the matchday started, by active team. */
	private Map<UUID, String> recordLines(Matchday matchday) {
		var lines = new HashMap<UUID, String>();
		standingsService.standingsBefore(matchday, null).forEach(standing -> lines.put(standing.getTeam().getId(), formatRecord(standing)));
		return lines;
	}

	/** "Seed 2", null without a stored seed. */
	private static String seedLine(Integer seed) {
		return seed == null ? null : "Seed " + seed;
	}

	private String encodeLogoBase64(Team team, SeasonTeam seasonTeam) {
		String logoUrl = seasonTeam != null ? seasonTeam.getEffectiveLogoUrl() : team.getLogoUrl();
		if (logoUrl == null) {
			return null;
		}
		return encodeCardBase64(logoUrl);
	}

	private static String formatRecord(TeamStanding standing) {
		return standing.getWins() + "-" + standing.getLosses() + "-" + standing.getDraws();
	}

	/** The size of the matchday in its panel: large for a short one without race number, small for a very long one or to keep a counted match on one line. */
	static String titleClass(RaceHeader header) {
		if (COUNTED_MATCH.matcher(header.matchday()).matches()) return header.race() == null ? "alone counted" : "counted";
		if (header.matchday().length() > 36) return "long";
		if (header.race() != null) return "";
		return header.matchday().length() <= 8 ? "large" : "alone";
	}

	static String formatTeamNameHtml(String name) {
		if (name == null) {
			return "";
		}
		String[] words = Arrays.stream(name.trim().split("\\s+")).map(HtmlUtils::htmlEscape).toArray(String[]::new);
		if (words.length <= 3) {
			return String.join("<br>", words);
		}
		return words[0] + "<br>" + words[1] + "<br>" + String.join(" ", Arrays.copyOfRange(words, 2, words.length));
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process("admin/overlay-render", ctx);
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
		log.info("Saved custom overlay template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset overlay template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}
}
