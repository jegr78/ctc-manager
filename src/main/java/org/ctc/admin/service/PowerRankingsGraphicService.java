package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.ctc.admin.dto.PowerRankingsGraphicData;
import org.ctc.admin.dto.PowerRankingsGraphicData.PowerRankingEntry;
import org.ctc.domain.model.SeasonTeam;
import org.ctc.domain.model.Team;
import org.ctc.domain.service.PowerRankingService.Sheet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
public class PowerRankingsGraphicService extends AbstractGraphicService implements TemplateManageable {

	private static final String DEFAULT_TEMPLATE = "templates/admin/power-rankings-render.html";
	private static final String DEFAULT_TEMPLATE_PATH = "admin/power-rankings-render";
	private static final String CUSTOM_TEMPLATE_FILE = "power-rankings-template.html";
	private static final String PORTRAIT_TEMPLATE = "admin/power-rankings-portrait-render";

	public PowerRankingsGraphicService(TemplateEngine templateEngine,
	                                   @Value("${app.upload-dir:uploads}") String uploadDir) {
		super(templateEngine, uploadDir);
	}

	public byte[] generateRankings(Sheet sheet) throws IOException {
		List<PowerRankingEntry> entries = entries(sheet);
		int mid = (entries.size() + 1) / 2;
		List<PowerRankingEntry> leftColumn = entries.subList(0, Math.min(mid, entries.size()));
		List<PowerRankingEntry> rightColumn = mid < entries.size() ? entries.subList(mid, entries.size()) : List.of();

		var data = new PowerRankingsGraphicData(
				sheet.title(), sheet.subtitle(),
				encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"),
				encodeClasspathResource(FONT_CLASSPATH, "font/woff2"),
				entries, leftColumn, rightColumn
		);

		var ctx = new Context();
		ctx.setVariable("data", data);

		String html = renderTemplate(ctx);
		return renderToBytes(html, false);
	}

	/**
	 * The rankings in the given order as 1080×1350 social media portraits of at most ten rows each, always from
	 * the bundled portrait template.
	 */
	public List<byte[]> generateRankingsPortraits(Sheet sheet) throws IOException {
		var pages = SocialPages.split(entries(sheet));
		List<byte[]> out = new ArrayList<>(pages.size());
		for (int i = 0; i < pages.size(); i++) {
			var ctx = new Context();
			ctx.setVariable("title", sheet.title());
			ctx.setVariable("subtitle", sheet.subtitle());
			ctx.setVariable("pageLabel", pages.size() == 1 ? null : (i + 1) + " / " + pages.size());
			ctx.setVariable("entries", pages.get(i));
			ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
			ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
			out.add(renderToBytes(templateEngine.process(PORTRAIT_TEMPLATE, ctx), true));
		}
		return out;
	}

	private List<PowerRankingEntry> entries(Sheet sheet) {
		var entries = new ArrayList<PowerRankingEntry>();
		for (var seasonTeam : sheet.teams()) {
			Team team = seasonTeam.getTeam();
			entries.add(new PowerRankingEntry(entries.size() + 1, team.getName(), team.getShortName(), encodeLogoBase64(seasonTeam),
					seasonTeam.getEffectivePrimaryColor(), seasonTeam.getEffectiveSecondaryColor(), seasonTeam.getEffectiveAccentColor()));
		}
		return entries;
	}

	private String encodeLogoBase64(SeasonTeam seasonTeam) {
		String logoUrl = seasonTeam.getEffectiveLogoUrl();
		if (logoUrl == null) {
			return null;
		}
		return encodeCardBase64(logoUrl);
	}

	private String renderTemplate(Context ctx) throws IOException {
		Path customTemplate = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
		if (Files.exists(customTemplate)) {
			String template = Files.readString(customTemplate);
			return processStringTemplate(template, ctx);
		}
		return templateEngine.process(DEFAULT_TEMPLATE_PATH, ctx);
	}

	private byte[] renderToBytes(String html, boolean portrait) throws IOException {
		Path tempFile = Files.createTempFile("power-rankings-", ".png");
		try {
			if (portrait) {
				renderPortraitScreenshot(html, tempFile);
			} else {
				renderScreenshot(html, tempFile);
			}
			return Files.readAllBytes(tempFile);
		} finally {
			Files.deleteIfExists(tempFile);
		}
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
		log.info("Saved custom power rankings template");
	}

	public void resetTemplate() throws IOException {
		Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
		log.info("Reset power rankings template to default");
	}

	public boolean hasCustomTemplate() {
		return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
	}

	@Override
	public String customTemplateFile() {
		return CUSTOM_TEMPLATE_FILE;
	}
}
