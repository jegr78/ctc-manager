package org.ctc.admin.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.model.InfoGraphicContent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/** Renders an info graphic to a 1920×1080 PNG in the broadcast graphic design. */
@Slf4j
@Service
public class InfoGraphicGraphicService extends AbstractGraphicService implements TemplateManageable {

    private static final String DEFAULT_TEMPLATE = "templates/admin/info-graphic-render.html";
    private static final String CUSTOM_TEMPLATE_FILE = "info-graphic-template.html";

    public InfoGraphicGraphicService(TemplateEngine templateEngine,
                                     @Value("${app.upload-dir:uploads}") String uploadDir) {
        super(templateEngine, uploadDir);
    }

    public byte[] render(int seasonYear, InfoGraphicContent content) throws IOException {
        var model = InfoGraphicRenderModel.of(seasonYear, content);
        var ctx = new Context();
        ctx.setVariable("fontBase64", encodeClasspathResource(FONT_CLASSPATH, "font/woff2"));
        ctx.setVariable("ctcLogoBase64", encodeClasspathResource(CTC_LOGO_CLASSPATH, "image/png"));
        ctx.setVariable("seasonYear", model.seasonYear());
        ctx.setVariable("titleLine1", model.titleLine1());
        ctx.setVariable("titleLine2", model.titleLine2());
        ctx.setVariable("footer", model.footer());
        ctx.setVariable("bullets", model.bullets());
        ctx.setVariable("bodyStyle", model.bodyStyle());
        Path custom = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
        String html = Files.exists(custom)
                ? processStringTemplate(Files.readString(custom), ctx)
                : templateEngine.process("admin/info-graphic-render", ctx);
        Path temporary = Files.createTempFile("ctc-info-graphic-", ".png");
        try {
            renderScreenshot(html, temporary);
            return Files.readAllBytes(temporary);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public String loadTemplate() throws IOException {
        Path custom = uploadDir.resolve(CUSTOM_TEMPLATE_FILE);
        return Files.exists(custom) ? Files.readString(custom) : loadDefaultTemplate();
    }

    public String loadDefaultTemplate() throws IOException {
        try (var is = new ClassPathResource(DEFAULT_TEMPLATE).getInputStream()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public void saveTemplate(String content) throws IOException {
        Files.createDirectories(uploadDir);
        Files.writeString(uploadDir.resolve(CUSTOM_TEMPLATE_FILE), content);
        log.info("Saved custom info graphic template");
    }

    @Override
    public void resetTemplate() throws IOException {
        Files.deleteIfExists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
        log.info("Reset info graphic template to default");
    }

    @Override
    public boolean hasCustomTemplate() {
        return Files.exists(uploadDir.resolve(CUSTOM_TEMPLATE_FILE));
    }

    @Override
    public String customTemplateFile() {
        return CUSTOM_TEMPLATE_FILE;
    }
}
