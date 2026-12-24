package org.ctc.admin.service;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.StandingsService;
import org.ctc.domain.service.StandingsService.TeamStanding;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class MatchdayResultsGraphicService extends AbstractMatchdayGraphicService {

	private static final String DEFAULT_TEMPLATE = "admin/matchday-results-render";
	private static final String CUSTOM_TEMPLATE_FILE = "matchday-results-template.html";
	private static final String PORTRAIT_TEMPLATE = "admin/matchday-results-portrait-render";

	public MatchdayResultsGraphicService(TemplateEngine templateEngine,
	                                     StandingsService standingsService,
	                                     SeasonTeamRepository seasonTeamRepository,
	                                     @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, standingsService, seasonTeamRepository, uploadDir);
	}

	public byte[] generateResults(Matchday matchday) throws IOException {
		return generateResults(matchday, null);
	}

	/** Only the matches of the group; null shows all of them. */
	public byte[] generateResults(Matchday matchday, UUID groupId) throws IOException {
		var data = prepareBaseContext(matchday, groupId);

		var ctx = new Context();
		ctx.setVariable("data", data);

		String html = renderTemplate(ctx);
		return renderToBytes(html);
	}

	/** The results as a 1080×1350 social media portrait. */
	public byte[] generateResultsPortrait(Matchday matchday) throws IOException {
		return generateResultsPortrait(matchday, null);
	}

	/** Only the matches of the group; null shows all of them. */
	public byte[] generateResultsPortrait(Matchday matchday, UUID groupId) throws IOException {
		var ctx = new Context();
		ctx.setVariable("data", prepareBaseContext(matchday, groupId));
		return renderPortrait(PORTRAIT_TEMPLATE, ctx);
	}

	/** Results stand beside the table they led to. */
	@Override
	protected List<TeamStanding> shownStandings(Matchday matchday, UUID groupId) {
		return standingsService.standingsThrough(matchday, groupId);
	}

	@Override
	protected String getTemplateFileName() {
		return CUSTOM_TEMPLATE_FILE;
	}

	@Override
	protected String getDefaultTemplatePath() {
		return DEFAULT_TEMPLATE;
	}
}
