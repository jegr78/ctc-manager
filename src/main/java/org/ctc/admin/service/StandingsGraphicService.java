package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.PhaseLayout;
import org.ctc.domain.model.Season;
import org.ctc.domain.model.SeasonPhase;
import org.ctc.domain.model.SeasonPhaseGroup;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class StandingsGraphicService extends AbstractGraphicService {

	private static final String TEMPLATE_PATH = "admin/standings-render";
	private static final String PORTRAIT_TEMPLATE = "admin/standings-portrait-render";

	private final StandingsService standingsService;
	private final SeasonTeamRepository seasonTeamRepository;

	public StandingsGraphicService(TemplateEngine templateEngine,
	                               StandingsService standingsService,
	                               SeasonTeamRepository seasonTeamRepository,
	                               @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
		this.standingsService = standingsService;
		this.seasonTeamRepository = seasonTeamRepository;
	}

	public List<byte[]> generateStandingsBytes(Season season, SeasonPhase phase) throws IOException {
		if (phase.getLayout() == PhaseLayout.GROUPS) {
			List<SeasonPhaseGroup> groups = phase.getGroups().stream()
					.sorted(Comparator.comparingInt(SeasonPhaseGroup::getSortIndex))
					.toList();
			List<byte[]> out = new ArrayList<>(groups.size());
			for (SeasonPhaseGroup g : groups) {
				out.add(renderSingleStandings(season, phase, g, g.getId()));
			}
			return out;
		}
		return List.of(renderSingleStandings(season, phase, null, null));
	}

	/** One table of every team of the phase; a group phase lists all groups together in the combined order. */
	public byte[] generateCombinedStandings(Season season, SeasonPhase phase) throws IOException {
		return renderSingleStandings(season, phase, null, null);
	}

	/**
	 * The phase's combined table as 1080×1350 social media portraits of at most ten rows each, always from the
	 * bundled portrait template.
	 */
	public List<byte[]> generateStandingsPortraits(Season season, SeasonPhase phase) throws IOException {
		var pages = SocialPages.split(rows(season, phase, null));
		List<byte[]> out = new ArrayList<>(pages.size());
		for (int i = 0; i < pages.size(); i++) {
			Context ctx = new Context();
			ctx.setVariable("title", "CTC " + season.getYear() + " Standings");
			ctx.setVariable("phaseLabel", phaseLabel(phase, null));
			ctx.setVariable("pageLabel", pages.size() == 1 ? null : (i + 1) + " / " + pages.size());
			ctx.setVariable("standings", pages.get(i));
			ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
			ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
			out.add(renderPortrait(templateEngine.process(PORTRAIT_TEMPLATE, ctx)));
		}
		return out;
	}

	private List<StandingsRow> rows(Season season, SeasonPhase phase, @Nullable UUID groupId) {
		List<TeamStanding> standings = standingsService.officialStandings(phase.getId(), groupId);
		Map<UUID, SeasonTeam> seasonTeamsByTeamId = seasonTeamRepository.findBySeasonId(season.getId()).stream()
				.collect(Collectors.toMap(st -> st.getTeam().getId(), st -> st, (a, b) -> a));

		List<StandingsRow> rows = new ArrayList<>(standings.size());
		for (int i = 0; i < standings.size(); i++) {
			TeamStanding ts = standings.get(i);
			Team team = ts.getTeam();
			SeasonTeam st = seasonTeamsByTeamId.get(team.getId());
			rows.add(new StandingsRow(
					i + 1,
					team.getName(),
					team.getShortName(),
					st != null ? encodeCardBase64(st.getEffectiveLogoUrl()) : null,
					st != null ? Optional.ofNullable(st.getEffectivePrimaryColor()).orElse("#444") : "#444",
					ts.getWins(),
					ts.getDraws(),
					ts.getLosses(),
					ts.getPointDifferenceLabel(),
					ts.getPoints()
			));
		}
		return rows;
	}

	private byte[] renderSingleStandings(Season season, SeasonPhase phase, @Nullable SeasonPhaseGroup group,
	                                     @Nullable UUID groupId) throws IOException {
		List<StandingsRow> rows = rows(season, phase, groupId);
		int rowCount = Math.max(1, rows.size());
		int tableAvailablePx = 1080 - 240;
		int rowHeightPx = Math.max(36, Math.min(80, tableAvailablePx / rowCount));
		int fontSizePx = Math.max(18, Math.min(36, rowHeightPx - 10));
		int logoSizePx = Math.max(28, Math.min(60, rowHeightPx - 8));
		int posFontSizePx = Math.min(44, fontSizePx + 4);

		Context ctx = new Context();
		ctx.setVariable("seasonYear", season.getYear());
		ctx.setVariable("phaseLabel", phaseLabel(phase, group));
		ctx.setVariable("standings", rows);
		ctx.setVariable("rowHeightPx", rowHeightPx);
		ctx.setVariable("fontSizePx", fontSizePx);
		ctx.setVariable("logoSizePx", logoSizePx);
		ctx.setVariable("posFontSizePx", posFontSizePx);
		ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
		ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));

		String html = templateEngine.process(TEMPLATE_PATH, ctx);
		return renderToBytes(html);
	}

	private static String phaseLabel(SeasonPhase phase, @Nullable SeasonPhaseGroup group) {
		String type = phase.getPhaseType().name();
		if (group != null) {
			return type + " — " + group.getName().toUpperCase(java.util.Locale.ROOT);
		}
		return phase.getLayout() == PhaseLayout.GROUPS ? type + " — OVERALL" : type;
	}

	private byte[] renderPortrait(String html) throws IOException {
		Path tempFile = Files.createTempFile("standings-portrait-", ".png");
		try {
			renderPortraitScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	private byte[] renderToBytes(String html) throws IOException {
		Path tempFile = Files.createTempFile("standings-graphic-", ".png");
		try {
			renderScreenshot(html, tempFile);
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
	}

	public record StandingsRow(
			int position,
			String teamName,
			String teamShortName,
			@Nullable String teamLogoBase64,
			String primaryColor,
			int wins,
			int draws,
			int losses,
			String pointDifference,
			int points
	) {
	}
}
