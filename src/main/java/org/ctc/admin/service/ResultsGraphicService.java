package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceClassification;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceOutcome;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.ScoringService;
import org.ctc.domain.service.StandingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class ResultsGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final String DEFAULT_TEMPLATE = "templates/admin/results-render.html";
	private static final String CUSTOM_TEMPLATE_FILE = "results-template.html";

	private final ScoringService scoringService;
	private final TeamCardService teamCardService;
	private final RaceLineupRepository raceLineupRepository;

	private final StandingsService standingsService;

	public ResultsGraphicService(TemplateEngine templateEngine,
	                             StandingsService standingsService,
	                             ScoringService scoringService,
	                             RaceLineupRepository raceLineupRepository,
	                             TeamCardService teamCardService,
	                             @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
		this.teamCardService = teamCardService;
		this.scoringService = scoringService;
		this.raceLineupRepository = raceLineupRepository;
	}

	public String generateResults(Race race) throws IOException {
		String html = buildHtml(race);

		Path raceDir = uploadDir.resolve("races").resolve(race.getId().toString());
		Files.createDirectories(raceDir);
		Path outputFile = raceDir.resolve("results.png");

		renderScreenshot(html, outputFile);

		log.info("Generated results graphic: {}", outputFile);
		return "/uploads/races/" + race.getId() + "/results.png";
	}

	public byte[] generateResultsBytes(Race race) throws IOException {
		String html = buildHtml(race);
		Path tempFile = Files.createTempFile("race-result-", ".png");
		try {
			renderScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	String buildHtml(Race race) throws IOException {
		if (race.getHomeTeam() == null || race.getAwayTeam() == null) {
			throw new IllegalStateException("Race has no teams assigned");
		}
		if (race.getResults().isEmpty() && !WalkoverScoring.isWalkover(race)) {
			throw new IllegalStateException("No results for this race");
		}

		var homeTeam = race.getHomeTeam();
		var awayTeam = race.getAwayTeam();
		var season = race.getMatchday().getSeason();

		var resultRows = buildResultRows(race);

		var cards = teamCardService.cardsAfter(race.getMatchday(), homeTeam, awayTeam);

		var penaltyTotals = scoringService.calculateRaceTotals(race, homeTeam.getId());
        int homeTotal = penaltyTotals.home().official();
        int awayTotal = penaltyTotals.away().official();

		String seasonName = race.getPlayoffMatchup() != null
				? race.getPlayoffMatchup().getRound().getPlayoff().getName()
				: season.title();

		var ctx = new Context();
		ctx.setVariable("seasonYear", String.valueOf(season.getYear()));
		ctx.setVariable("matchdayName", race.getMatchday().getLabel());
		ctx.setVariable("matchdayContext", matchdayContext(race, standingsService.groupNameOf(race)));
		ctx.setVariable("seasonName", seasonName);
		ctx.setVariable("homeTeamName", homeTeam.getShortName());
        ctx.setVariable("awayTeamName", awayTeam.getShortName());
		ctx.setVariable("homeCardBase64", cards.home());
		ctx.setVariable("awayCardBase64", cards.away());
		ctx.setVariable("homeTotal", homeTotal);
        ctx.setVariable("penaltyTotals", penaltyTotals);
		ctx.setVariable("awayTotal", awayTotal);
        var forfeiter = WalkoverScoring.forfeitingTeam(race);
        ctx.setVariable("homeIsWalkover", forfeiter != null && homeTeam.getId().equals(forfeiter.getId()));
        ctx.setVariable("awayIsWalkover", forfeiter != null && awayTeam.getId().equals(forfeiter.getId()));
		var tieBreakWinner = scoringService.singleLegTieBreakWinner(race);
		boolean homeTieBreak = tieBreakWinner.filter(team -> team.getId().equals(homeTeam.getId())).isPresent();
		boolean awayTieBreak = tieBreakWinner.isPresent() && !homeTieBreak;
		ctx.setVariable("homeIsWinner", homeTotal > awayTotal || homeTotal == awayTotal && homeTieBreak);
		ctx.setVariable("awayIsWinner", awayTotal > homeTotal || homeTotal == awayTotal && awayTieBreak);
		ctx.setVariable("homeIsTieBreakWinner", homeTieBreak);
		ctx.setVariable("awayIsTieBreakWinner", awayTieBreak);
		ctx.setVariable("resultRows", resultRows);
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));

		return renderTemplate(ctx);
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process("admin/results-render", ctx);
	}

	public String loadTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			return Files.readString(customTemplate);
		}
		return loadDefaultTemplate();
	}

	public String loadDefaultTemplate() throws IOException {
		var resource = new org.springframework.core.io.ClassPathResource(DEFAULT_TEMPLATE);
		try (var is = resource.getInputStream()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	public void saveTemplate(String content) throws IOException {
		Files.createDirectories(uploadDir);
		Files.writeString(uploadDir.resolve(CUSTOM_TEMPLATE_FILE), content);
		log.info("Saved custom results template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset results template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}

	List<DriverResultRow> buildResultRows(Race race) {
        if (WalkoverScoring.isWalkover(race)) return List.of();
		var homeTeamId = race.getHomeTeam().getId();
		var raceId = race.getId();

		var byPoints = Comparator.comparingInt(RaceResult::getPointsTotal).reversed()
				.thenComparingInt(result -> RaceClassification.order(result.getPosition()));

		var homeResults = race.getResults().stream()
				.filter(r -> scoringService.isDriverInTeam(r, raceId, homeTeamId))
				.sorted(byPoints)
				.toList();
		var awayResults = race.getResults().stream()
				.filter(r -> !scoringService.isDriverInTeam(r, raceId, homeTeamId))
				.sorted(byPoints)
				.toList();

		var rows = new ArrayList<DriverResultRow>();
		var lineups = raceLineupRepository.findByRaceId(raceId).stream()
				.collect(Collectors.toMap(row -> row.getDriver().getId(), row -> row));
		for (int i = 0, size = teamDrivers(race); i < size; i++) {
			var homeLineup = i < homeResults.size() ? lineupOf(race, homeResults.get(i), lineups) : null;
			var awayLineup = i < awayResults.size() ? lineupOf(race, awayResults.get(i), lineups) : null;
			String homeName = homeLineup != null ? homeLineup.shownPsnId() : "n/a";
			String homeNick = homeLineup != null ? homeLineup.shownNickname() : "";
			int homePoints = i < homeResults.size() ? homeResults.get(i).getPointsTotal() : 0;
			String awayName = awayLineup != null ? awayLineup.shownPsnId() : "n/a";
			String awayNick = awayLineup != null ? awayLineup.shownNickname() : "";
			int awayPoints = i < awayResults.size() ? awayResults.get(i).getPointsTotal() : 0;
			boolean homeIsGuest = homeLineup != null && homeLineup.isGuest();
			boolean awayIsGuest = awayLineup != null && awayLineup.isGuest();
			rows.add(new DriverResultRow(homeName, homeNick, homePoints, awayPoints, awayName, awayNick,
					homeIsGuest, awayIsGuest, outcome(homeResults, i), outcome(awayResults, i)));
		}
		return rows;
	}

	private static RaceOutcome outcome(List<RaceResult> results, int index) {
		return index < results.size() ? results.get(index).shownOutcome() : RaceOutcome.FINISHED;
	}

	private static RaceLineup lineupOf(Race race, RaceResult result, Map<UUID, RaceLineup> lineups) {
		var lineup = lineups.get(result.getDriver().getId());
		return lineup != null ? lineup : new RaceLineup(race, result.getDriver(), null);
	}

	public record DriverResultRow(String homeDriver, String homeNickname, int homePoints,
	                              int awayPoints, String awayDriver, String awayNickname,
	                              boolean homeIsGuest, boolean awayIsGuest, RaceOutcome homeOutcome, RaceOutcome awayOutcome) {
        public DriverResultRow(String homeDriver, String homeNickname, int homePoints, int awayPoints, String awayDriver,
                               String awayNickname, boolean homeIsGuest, boolean awayIsGuest) {
            this(homeDriver, homeNickname, homePoints, awayPoints, awayDriver, awayNickname, homeIsGuest, awayIsGuest, RaceOutcome.FINISHED, RaceOutcome.FINISHED);
        }

        /** Shown beside the name; null for a driver who finished. */
        public String getHomeMarker() { return homeOutcome == RaceOutcome.FINISHED ? null : homeOutcome.name(); }
        public String getAwayMarker() { return awayOutcome == RaceOutcome.FINISHED ? null : awayOutcome.name(); }

        /** Saved custom templates still read these. */
        public boolean isHomeDisqualified() { return homeOutcome == RaceOutcome.DSQ; }
        public boolean isAwayDisqualified() { return awayOutcome == RaceOutcome.DSQ; }
	}
}
