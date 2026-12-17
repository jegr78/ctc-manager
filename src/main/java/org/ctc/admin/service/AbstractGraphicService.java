package org.ctc.admin.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.StringTemplateResolver;

@Slf4j
public abstract class AbstractGraphicService {

	protected static final String FONT_CLASSPATH = "static/admin/fonts/ConthraxSb.woff2";
	protected static final String CTC_LOGO_CLASSPATH = "static/admin/img/ctc-logo-white.png";

	/** Driver rows per team on lineup and result graphics. */
	protected static int teamDrivers(org.ctc.domain.model.Race race) {
		return race.getMatchday().getSeason().getLineupSize();
	}

	protected final TemplateEngine templateEngine;
	protected final Path uploadDir;

	protected AbstractGraphicService(TemplateEngine templateEngine, String uploadDir) {
		this.templateEngine = templateEngine;
		this.uploadDir = Paths.get(uploadDir).toAbsolutePath().normalize();
	}

    protected org.ctc.domain.picks.RenderedPickGraphic publicationGraphic(Context context,
            String customFilename, String builtinSource, java.util.Set<org.ctc.domain.model.PickDisclosureField> builtinFields) throws IOException {
        Path custom = uploadDir.resolve(customFilename);
        boolean known = !Files.exists(custom);
        String source = known ? builtinSource : Files.readString(custom);
        String html = processStringTemplate(source, context);
        Path temporary = Files.createTempFile("ctc-pick-publication-", ".png");
        try {
            renderScreenshot(html, temporary);
            return new org.ctc.domain.picks.RenderedPickGraphic(Files.readAllBytes(temporary),
                    org.ctc.domain.model.PickPublicationAttempt.manifestHash(source), known ? builtinFields : java.util.Set.of());
        } finally { Files.deleteIfExists(temporary); }
    }

	protected void renderScreenshot(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1920, 1080, false, outputFile);
	}

	/** Renders a 1080×1350 (4:5) social media portrait. */
	protected void renderPortraitScreenshot(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1080, 1350, false, outputFile);
	}

	protected void renderScreenshotTransparent(String html, Path outputFile) throws IOException {
		SandboxedHtmlRenderer.screenshot(html, 1920, 1080, true, outputFile);
	}

	protected String encodeCardBase64(String cardUrl) {
		if (cardUrl == null || !cardUrl.startsWith("/uploads/")) {
			return null;
		}
		try {
			Path cardFile = uploadDir.resolve(cardUrl.substring("/uploads/".length())).normalize();
			if (!cardFile.startsWith(uploadDir)) {
				return null;
			}
			if (Files.exists(cardFile)) {
				byte[] bytes = Files.readAllBytes(cardFile);
				return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
			}
		} catch (IOException e) {
			log.warn("Failed to encode card: {}", cardUrl, e);
		}
		return null;
	}

	protected String encodeClasspathResource(String classpathLocation, String mimeType) {
		try {
			var resource = new ClassPathResource(classpathLocation);
			if (resource.exists()) {
				try (var is = resource.getInputStream()) {
					byte[] bytes = is.readAllBytes();
					return "data:" + mimeType + ";base64," + Base64.getEncoder().encodeToString(bytes);
				}
			}
		} catch (IOException e) {
			log.warn("Failed to encode classpath resource: {}", classpathLocation, e);
		}
		return null;
	}

	protected String sanitizeFilename(String name) {
		return name.replaceAll("[^a-zA-Z0-9._-]", "_");
	}

	protected String processStringTemplate(String template, Context ctx) {
		var engine = new SpringTemplateEngine();
		var resolver = new StringTemplateResolver();
		resolver.setTemplateMode(TemplateMode.HTML);
		engine.setTemplateResolver(resolver);
		return engine.process(template, ctx);
	}

	protected String buildCardPath(String seasonId, String teamShortName) {
		return "/uploads/team-cards/" + seasonId + "/" + sanitizeFilename(teamShortName) + ".png";
	}
}
