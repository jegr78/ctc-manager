package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Match;
import org.ctc.domain.model.Race;
import org.ctc.domain.model.RaceNumbering;
import org.ctc.domain.model.WalkoverScoring;
import org.ctc.domain.service.ScoringService;
import org.ctc.domain.service.StandingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class MatchResultsGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final String DEFAULT_TEMPLATE = "templates/admin/match-results-render.html";
	private static final String CUSTOM_TEMPLATE_FILE = "match-results-template.html";
	private static final String PORTRAIT_TEMPLATE = "admin/match-results-portrait-render";

	private final ScoringService scoringService;
	private final TeamCardService teamCardService;

	private final StandingsService standingsService;

	public MatchResultsGraphicService(TemplateEngine templateEngine,
	                                  StandingsService standingsService,
	                                  ScoringService scoringService,
	                                  TeamCardService teamCardService,
	                                  @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
		this.teamCardService = teamCardService;
		this.scoringService = scoringService;
	}

	public byte[] generateMatchResults(Match match) throws IOException {
		String html = buildHtml(match);

		Path tempFile = Files.createTempFile("match-results-", ".png");
		try {
			renderScreenshot(html, tempFile);
			log.info("Generated match results graphic for match {}", match.getId());
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	/** The match result as a 1080×1350 social media portrait, always from the bundled portrait template. */
	public byte[] generateMatchResultsPortrait(Match match) throws IOException {
		String html = buildPortraitHtml(match);
		Path tempFile = Files.createTempFile("match-results-portrait-", ".png");
		try {
			renderPortraitScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	String buildPortraitHtml(Match match) throws IOException {
		return templateEngine.process(PORTRAIT_TEMPLATE, buildContext(match));
	}

	String buildHtml(Match match) throws IOException {
		return renderTemplate(buildContext(match));
	}

	private Context buildContext(Match match) throws IOException {
		if (match.getHomeTeam() == null) {
			throw new IllegalStateException("Match has no home team");
		}
		if (match.getAwayTeam() == null) {
			throw new IllegalStateException("Match has no away team");
		}
		if (match.getRaces().isEmpty() && match.getWalkoverTeam() == null) {
			throw new IllegalStateException("Match has no races");
		}

		var homeTeam = match.getHomeTeam();
		var awayTeam = match.getAwayTeam();
		var season = match.getMatchday().getSeason();

		var raceRows = buildRaceRows(match);

		var cards = teamCardService.cardsAfter(match.getMatchday(), homeTeam, awayTeam);

		boolean scored = !raceRows.isEmpty() || match.getHomeScore() != null && match.getAwayScore() != null;
		int homeTotal = 0;
		int awayTotal = 0;
		if (!raceRows.isEmpty()) {
			homeTotal = raceRows.stream().mapToInt(RaceResultRow::homePoints).sum();
			awayTotal = raceRows.stream().mapToInt(RaceResultRow::awayPoints).sum();
		} else if (scored) {
			homeTotal = match.getHomeScore();
			awayTotal = match.getAwayScore();
		}

		var ctx = new Context();
		ctx.setVariable("seasonYear", String.valueOf(season.getYear()));
		ctx.setVariable("matchdayName", match.getMatchday().getLabel());
		ctx.setVariable("matchdayContext", matchdayContext(match, standingsService.groupNameOf(match)));
		ctx.setVariable("seasonName", season.title());
		ctx.setVariable("homeCardBase64", cards.home());
		ctx.setVariable("awayCardBase64", cards.away());
		ctx.setVariable("homeTotal", scored ? homeTotal : null);
		ctx.setVariable("awayTotal", scored ? awayTotal : null);
		var tieBreakWinner = match.getTieBreakWinner();
		boolean homeTieBreak = homeTotal == awayTotal && tieBreakWinner != null && tieBreakWinner.getId().equals(homeTeam.getId());
		boolean awayTieBreak = homeTotal == awayTotal && tieBreakWinner != null && tieBreakWinner.getId().equals(awayTeam.getId());
		ctx.setVariable("homeIsWinner", homeTotal > awayTotal || homeTieBreak);
		ctx.setVariable("awayIsWinner", awayTotal > homeTotal || awayTieBreak);
		ctx.setVariable("homeIsTieBreakWinner", homeTieBreak);
		ctx.setVariable("awayIsTieBreakWinner", awayTieBreak);
		var forfeiter = match.getRaces().stream().filter(WalkoverScoring::isPlayoffWalkover)
                .map(WalkoverScoring::forfeitingTeam).findFirst().orElse(match.getWalkoverTeam());
        ctx.setVariable("homeIsWalkover", forfeiter != null && homeTeam.getId().equals(forfeiter.getId()));
        ctx.setVariable("awayIsWalkover", forfeiter != null && awayTeam.getId().equals(forfeiter.getId()));
		ctx.setVariable("raceRows", raceRows);
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
		return ctx;
	}

	List<RaceResultRow> buildRaceRows(Match match) {

        if (match.getWalkoverTeam() != null && match.getRaces().stream().noneMatch(WalkoverScoring::isPlayoffWalkover)) return List.of(new RaceResultRow("Walkover", match.getOfficialHomeScore(), match.getOfficialAwayScore()));
		UUID homeTeamId = match.getHomeTeam().getId();
		var rows = new ArrayList<RaceResultRow>();
		int raceNumber = 0;
        var walkovers = new java.util.HashSet<UUID>();

        for (Race race : org.ctc.domain.model.TieBreakRule.ordered(match.getRaces())) {
            if (WalkoverScoring.isWalkover(race)) {
                if (walkovers.add(WalkoverScoring.pairingId(race))) {
                    var score = WalkoverScoring.score(race, homeTeamId);
                    rows.add(new RaceResultRow("Walkover", score.home(), score.away()));
                }
                continue;
            }
			if (race.getResults().isEmpty()) {
				continue;
			}
			raceNumber++;

            var totals = scoringService.calculateRaceTotals(race, homeTeamId);
            rows.add(new RaceResultRow(RaceNumbering.label(race, raceNumber), totals.home().official(), totals.away().official()));
		}
		return rows;
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process("admin/match-results-render", ctx);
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
		log.info("Saved custom match results template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset match results template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}

	/** The label is null for the only race of a match. */
	public record RaceResultRow(String label, int homePoints, int awayPoints) {
	}
}
