package org.ctc.admin.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceLineup;
import org.ctc.domain.model.RaceResult;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.RaceLineupRepository;
import org.ctc.domain.service.ScoringService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class ProvisionalScoresGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final String DEFAULT_TEMPLATE_PATH = "templates/admin/provisional-scores-render.html";
	private static final String DEFAULT_TEMPLATE_VIEW = "admin/provisional-scores-render";
	private static final String CUSTOM_TEMPLATE_FILE = "provisional-scores-template.html";

	private final ScoringService scoringService;
	private final RaceLineupRepository raceLineupRepository;
	private final PlaywrightScreenshotter screenshotter;

	public ProvisionalScoresGraphicService(TemplateEngine templateEngine,
	                                       ScoringService scoringService,
	                                       RaceLineupRepository raceLineupRepository,
	                                       @Value("${app.upload-dir:uploads}") String uploadDir,
	                                       PlaywrightScreenshotter screenshotter) {
		super(templateEngine, uploadDir);
		this.scoringService = scoringService;
		this.raceLineupRepository = raceLineupRepository;
		this.screenshotter = screenshotter;
	}

	public String generateProvisionalFile(Race race) throws IOException {
		if (org.ctc.domain.model.WalkoverScoring.isWalkover(race)) {
			throw new BusinessRuleException("Walkover match has no provisional scores");
		}
		if (race.getResults().isEmpty()) {
			throw new IllegalStateException("No results for this race");
		}
		Team homeTeam = race.getHomeTeam();
		Team awayTeam = race.getAwayTeam();
		if (homeTeam == null) {
			throw new IllegalStateException("Race has no home team");
		}
		if (awayTeam == null) {
			throw new IllegalStateException("Race has no away team");
		}

		Context ctx = buildContext(race, resolveRaceIndex(race), homeTeam, awayTeam);
		String html = renderTemplate(ctx);
		Path raceDir = uploadDir.resolve("races").resolve(race.getId().toString());
		Files.createDirectories(raceDir);
		Path outputFile = raceDir.resolve("provisional.png");
		renderScreenshot(html, outputFile);
		log.info("Generated provisional scores graphic file for race {}", race.getId());
		return "/uploads/races/" + race.getId() + "/provisional.png";
	}

	private int resolveRaceIndex(Race race) {
		var match = race.getMatch();
		if (match == null || match.getRaces() == null) {
			return 1;
		}
		var races = match.getRaces();
		for (int i = 0; i < races.size(); i++) {
			if (race.getId() != null && race.getId().equals(races.get(i).getId())) {
				return i + 1;
			}
		}
		return 1;
	}

	public byte[] generateProvisional(Race race, int raceIndex) throws IOException {
		if (org.ctc.domain.model.WalkoverScoring.isWalkover(race)) {
			throw new BusinessRuleException("Walkover match has no provisional scores");
		}
		if (race.getResults().isEmpty()) {
			throw new IllegalStateException("No results for this race");
		}
		Team homeTeam = race.getHomeTeam();
		Team awayTeam = race.getAwayTeam();
		if (homeTeam == null) {
			throw new IllegalStateException("Race has no home team");
		}
		if (awayTeam == null) {
			throw new IllegalStateException("Race has no away team");
		}

		Context ctx = buildContext(race, raceIndex, homeTeam, awayTeam);
		String html = renderTemplate(ctx);
		byte[] png = screenshotter.apply(html);
		log.info("Generated provisional scores graphic for race {} (raceIndex={})", race.getId(), raceIndex);
		return png;
	}

	/** The HTML of the graphic of unsaved rows, scored like the live score; the race's stored results stay untouched. */
	public String draftHtml(Race race, List<RaceResult> results) {
		Team homeTeam = race.getHomeTeam();
		Team awayTeam = race.getAwayTeam();
		if (homeTeam == null || awayTeam == null || results.isEmpty()) {
			throw new IllegalStateException("A draft graphic needs both teams and classified drivers");
		}
		int[] totals = scoringService.provisionalLegTotals(race, homeTeam.getId(), awayTeam.getId(), results);
		Context ctx = buildContext(race, resolveRaceIndex(race), homeTeam, awayTeam, results, totals);
		try {
			return renderTemplate(ctx);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	Context buildContext(Race race, int raceIndex, Team homeTeam, Team awayTeam) {
		return buildContext(race, raceIndex, homeTeam, awayTeam, race.getResults(), null);
	}

	private Context buildContext(Race race, int raceIndex, Team homeTeam, Team awayTeam, List<RaceResult> results,
	                             int[] draftTotals) {
		UUID homeTeamId = homeTeam.getId();
		UUID raceId = race.getId();

		List<ProvisionalRow> homeRows = new ArrayList<>();
		List<ProvisionalRow> awayRows = new ArrayList<>();
		for (RaceResult result : results) {
			boolean isGuest = raceLineupRepository.findByRaceIdAndDriverId(raceId, result.getDriver().getId())
					.map(RaceLineup::isGuest).orElse(false);
			ProvisionalRow row = toRow(result, isGuest);
			if (scoringService.isDriverInTeam(result, raceId, homeTeamId)) {
				homeRows.add(row);
			} else {
				awayRows.add(row);
			}
		}

		int teamDrivers = teamDrivers(race);
		while (homeRows.size() < teamDrivers) {
			homeRows.add(emptyRow());
		}
		while (awayRows.size() < teamDrivers) {
			awayRows.add(emptyRow());
		}

		var season = race.getMatchday().getSeason();
		String homeCardBase64 = encodeCardBase64(buildCardPath(season.getId().toString(), homeTeam.getShortName()));
		String awayCardBase64 = encodeCardBase64(buildCardPath(season.getId().toString(), awayTeam.getShortName()));
		if (homeCardBase64 == null) {
			throw new IllegalStateException("Team card not found for " + homeTeam.getShortName());
		}
		if (awayCardBase64 == null) {
			throw new IllegalStateException("Team card not found for " + awayTeam.getShortName());
		}

		int homeOverallPtsRace = homeRows.stream().mapToInt(ProvisionalRow::ptsRace).sum();
		int homeOverallPtsQuali = homeRows.stream().mapToInt(ProvisionalRow::ptsQuali).sum();
		int homeOverallPtsFl = homeRows.stream().mapToInt(ProvisionalRow::ptsFl).sum();
		int awayOverallPtsRace = awayRows.stream().mapToInt(ProvisionalRow::ptsRace).sum();
		int awayOverallPtsQuali = awayRows.stream().mapToInt(ProvisionalRow::ptsQuali).sum();
		int awayOverallPtsFl = awayRows.stream().mapToInt(ProvisionalRow::ptsFl).sum();
        var penaltyTotals = draftTotals == null ? scoringService.calculateRaceTotals(race, homeTeam.getId()) : null;
        int homeOverallTotal = draftTotals == null ? penaltyTotals.home().official() : draftTotals[0];
        int awayOverallTotal = draftTotals == null ? penaltyTotals.away().official() : draftTotals[1];

		Context ctx = new Context();
		ctx.setVariable("seasonYear", String.valueOf(season.getYear()));
		ctx.setVariable("seasonName", season.getName());
		ctx.setVariable("matchdayName", race.getMatchday().getLabel());
		int totalRaces = (race.getMatch() != null && race.getMatch().getRaces() != null)
				? race.getMatch().getRaces().size() : 0;
		ctx.setVariable("raceLabel", totalRaces > 1 ? "Race " + raceIndex : null);
		ctx.setVariable("homeTeamName", homeTeam.getName());
		ctx.setVariable("awayTeamName", awayTeam.getName());
		ctx.setVariable("homeCardBase64", homeCardBase64);
		ctx.setVariable("awayCardBase64", awayCardBase64);
		ctx.setVariable("homeRows", homeRows);
		ctx.setVariable("awayRows", awayRows);
		ctx.setVariable("homeOverallPtsRace", homeOverallPtsRace);
		ctx.setVariable("homeOverallPtsQuali", homeOverallPtsQuali);
		ctx.setVariable("homeOverallPtsFl", homeOverallPtsFl);
		ctx.setVariable("homeOverallTotal", homeOverallTotal);
        ctx.setVariable("penaltyTotals", penaltyTotals);
		ctx.setVariable("awayOverallPtsRace", awayOverallPtsRace);
		ctx.setVariable("awayOverallPtsQuali", awayOverallPtsQuali);
		ctx.setVariable("awayOverallPtsFl", awayOverallPtsFl);
		ctx.setVariable("awayOverallTotal", awayOverallTotal);
		var match = race.getMatch();
		ctx.setVariable("homeIsWalkover", match != null && match.isWalkoverFor(homeTeam));
		ctx.setVariable("awayIsWalkover", match != null && match.isWalkoverFor(awayTeam));
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
		return ctx;
	}

	private ProvisionalRow emptyRow() {
		return new ProvisionalRow("n/a", 0, 0, false, 0, 0, 0, 0, false);
	}

	private ProvisionalRow toRow(RaceResult result, boolean isGuest) {
		String driverName = result.getDriver() != null ? result.getDriver().getPsnId() : "?";
		return new ProvisionalRow(
				driverName,
				result.getClassificationPosition(),
				result.getQualiPosition(),
				result.isFastestLap(),
				result.getPointsRace(),
				result.getPointsQuali(),
				result.getPointsFl(),
				result.getPointsTotal(),
				isGuest, result.isDisqualified());
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process(DEFAULT_TEMPLATE_VIEW, ctx);
	}

	public String loadTemplate() throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			return Files.readString(customTemplate);
		}
		return loadDefaultTemplate();
	}

	public String loadDefaultTemplate() throws IOException {
		var resource = new org.springframework.core.io.ClassPathResource(DEFAULT_TEMPLATE_PATH);
		try (var is = resource.getInputStream()) {
			return new String(is.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	public void saveTemplate(String content) throws IOException {
		Files.createDirectories(uploadDir);
		Files.writeString(uploadDir.resolve(CUSTOM_TEMPLATE_FILE), content);
		log.info("Saved custom provisional scores template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset provisional scores template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}

	public record ProvisionalRow(String driverName, int position, int qualiPosition, boolean fastestLap,
	                              int ptsRace, int ptsQuali, int ptsFl, int total, boolean isGuest, boolean disqualified) {
        public ProvisionalRow(String driverName, int position, int qualiPosition, boolean fastestLap, int ptsRace,
                              int ptsQuali, int ptsFl, int total, boolean isGuest) {
            this(driverName, position, qualiPosition, fastestLap, ptsRace, ptsQuali, ptsFl, total, isGuest, false);
        }
        public String getClassificationLabel() { return disqualified ? "DSQ" : Integer.toString(position); }
	}
}
