package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.ctc.domain.repository.InfoGraphicRepository;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

/** Shared Thymeleaf collaborator that renders a template and writes the resulting HTML to disk. */
@Slf4j
@Service
public class TemplateWriter {

    private final TemplateEngine templateEngine;
    private final InfoGraphicRepository infoGraphics;
    private final SiteProperties properties;
    private final SignupPageProperties signup;

    public TemplateWriter(TemplateEngine templateEngine) {
        this(templateEngine, null, null, null);
    }

    @Autowired
    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The collaborators are shared Spring singletons by design.")
    public TemplateWriter(TemplateEngine templateEngine, InfoGraphicRepository infoGraphics, SiteProperties properties, SignupPageProperties signup) {
        this.templateEngine = templateEngine;
        this.infoGraphics = infoGraphics;
        this.properties = properties;
        this.signup = signup;
    }

    /** Writes the page to {@code outputFile}, with asset and root links relative to {@code outRoot}. */
    public void write(String templateName, Context context, Path outputFile, Path outRoot,
                      String activeSeasonId, String activeSeasonName) throws IOException {
        if (!outputFile.toAbsolutePath().normalize().startsWith(outRoot.toAbsolutePath().normalize())) {
            throw new IOException("Refusing to write outside the site output: " + outputFile);
        }
        // Calculate relative paths from the output file location
        // NP: all callers pass paths of the form dir.resolve("file.html") — always multi-component,
        // getParent() is guaranteed non-null. See config/spotbugs-exclude.xml TemplateWriter.write entry.
        Path relativeAssets = outputFile.getParent().relativize(outRoot.resolve("assets"));
        Path relativeRoot = outputFile.getParent().relativize(outRoot);
        context.setVariable("assetsPath", relativeAssets.toString().replace('\\', '/'));
        String rootStr = relativeRoot.toString().replace('\\', '/');
        context.setVariable("rootPath", rootStr.isEmpty() ? "." : rootStr);
        context.setVariable("share", SiteShare.of(properties == null ? null : properties.publicRoot(), outRoot, outputFile));
        render(templateName, context, outputFile, activeSeasonId, activeSeasonName);
    }

    /**
     * Writes {@code 404.html}. GitHub Pages serves it at any depth, so its links are absolute when a public base URL is
     * configured; it carries no share bar, because it has no address of its own.
     */
    public void writeNotFound(Context context, Path outRoot, String activeSeasonId, String activeSeasonName) throws IOException {
        String root = properties == null || properties.publicRoot() == null ? "." : properties.publicRoot();
        context.setVariable("rootPath", root);
        context.setVariable("assetsPath", root + "/assets");
        context.setVariable("share", null);
        render("site/not-found", context, outRoot.resolve("404.html"), activeSeasonId, activeSeasonName);
    }

    private void render(String templateName, Context context, Path outputFile, String activeSeasonId, String activeSeasonName)
            throws IOException {
        context.setVariable("activeSeasonPages", activeSeasonId == null || activeSeasonId.isEmpty() ? null : SiteAddresses.season(activeSeasonId));
        context.setVariable("activeSeasonName", activeSeasonName);
        context.setVariable("calendarEnabled", properties != null && properties.getCalendar().isActive());
        context.setVariable("signupEnabled", signup != null && signup.endpoint() != null);

        var documents = new java.util.ArrayList<DocumentLink>();
        boolean hasInfo = false;
        if (context.getVariable("season") instanceof org.ctc.domain.model.Season season) {
            context.setVariable("seasonPages", SiteAddresses.season(season.getId()));
            addDocument(documents, "Rulebook", season.getRulebookUrl());
            addDocument(documents, "Racing Etiquette", season.getRacingEtiquetteUrl());
            hasInfo = infoGraphics != null && infoGraphics.existsBySeasonId(season.getId());
        }
        context.setVariable("seasonDocumentLinks", java.util.List.copyOf(documents));
        context.setVariable("seasonHasInfo", hasInfo);
        context.setVariable("pageDescription", SiteDescriptions.of(templateName));
        String html = templateEngine.process(templateName, context);
        Files.writeString(outputFile, html);
        log.debug("Generated: {}", outputFile);
    }
    private static void addDocument(java.util.List<DocumentLink> documents, String label, String value) {
        String url = org.ctc.domain.model.SeasonDocumentLinks.normalize(value);
        if (url != null) documents.add(new DocumentLink(label, url));
    }

    public record DocumentLink(String label, String url) { }
}
