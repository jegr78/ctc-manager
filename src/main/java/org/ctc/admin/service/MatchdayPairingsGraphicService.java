package org.ctc.admin.service;

import java.io.IOException;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.Matchday;
import org.ctc.domain.repository.SeasonTeamRepository;
import org.ctc.domain.service.StandingsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class MatchdayPairingsGraphicService extends AbstractMatchdayGraphicService {

	private static final String DEFAULT_TEMPLATE = "admin/matchday-pairings-render";
	private static final String PORTRAIT_TEMPLATE = "admin/matchday-pairings-portrait-render";
	private static final String CUSTOM_TEMPLATE_FILE = "matchday-pairings-template.html";

	public MatchdayPairingsGraphicService(TemplateEngine templateEngine,
	                                      StandingsService standingsService,
	                                      SeasonTeamRepository seasonTeamRepository,
	                                      @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, standingsService, seasonTeamRepository, uploadDir);
	}

	public byte[] generatePairings(Matchday matchday) throws IOException {
		return generatePairings(matchday, null);
	}

	/** Only the matches of the group; null shows all of them. */
	public byte[] generatePairings(Matchday matchday, UUID groupId) throws IOException {
		var data = prepareBaseContext(matchday, groupId);

		var ctx = new Context();
		ctx.setVariable("data", data);

		String html = renderTemplate(ctx);
		return renderToBytes(html);
	}

	/** The pairings as a 1080×1350 social media portrait. */
	public byte[] generatePairingsPortrait(Matchday matchday) throws IOException {
		return generatePairingsPortrait(matchday, null);
	}

	/** Only the matches of the group; null shows all of them. */
	public byte[] generatePairingsPortrait(Matchday matchday, UUID groupId) throws IOException {
		var ctx = new Context();
		ctx.setVariable("data", prepareBaseContext(matchday, groupId));
		return renderPortrait(PORTRAIT_TEMPLATE, ctx);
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
