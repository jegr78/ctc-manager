package org.ctc.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.ctc.sitegen.SignupPageGenerator;
import org.ctc.sitegen.SignupPageProperties;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.sitegen.TemplateWriter;
import org.ctc.sitegen.publication.SitePublicationController;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaTypeFactory;
import org.thymeleaf.TemplateEngine;

/** The generated signup page on an origin of its own, below {@code /ctc/} and with the policy of the preview below {@code /preview/}. */
public final class SignupWebsite {

    public static final String INVITATION = "https://discord.example.test/invite";

    private final Path files = SitegenTestDir.create("signup-page");
    private final HttpServer server;

    public SignupWebsite() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
        server.createContext("/ctc/", exchange -> serve(exchange, "/ctc/", Map.of()));
        server.createContext("/preview/", exchange -> serve(exchange, "/preview/", Map.of("Content-Security-Policy", SitePublicationController.PREVIEW_POLICY)));
        server.start();
    }

    /** Writes the page for an application on this port; the only origin it admits is {@code localhost}. */
    public void generate(TemplateEngine templates, int applicationPort) throws IOException {
        var signup = new SignupPageProperties("http://localhost:" + applicationPort, INVITATION);
        var site = new SiteProperties();
        site.setPublicBaseUrl(address());
        new SignupPageGenerator(signup, site, new TemplateWriter(templates, null, site, signup)).generate(files, null, null, new SiteGeneratorService.GenerationResult());
    }

    public String origin(String host) {
        return "http://" + host + ":" + server.getAddress().getPort();
    }

    public String address() {
        return origin("localhost") + "/ctc/";
    }

    public String page() {
        return address() + "signup.html";
    }

    public void stop() {
        server.stop(0);
    }

    private void serve(HttpExchange exchange, String root, Map<String, String> headers) throws IOException {
        try (exchange) {
            String name = exchange.getRequestURI().getPath().substring(root.length());
            var asset = new ClassPathResource("static/site/" + name.replaceFirst("^assets/", ""));
            boolean isPage = name.equals("signup.html");
            if (name.contains("..") || !isPage && !asset.exists()) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            byte[] content = isPage ? Files.readAllBytes(files.resolve(name)) : asset.getContentAsByteArray();
            headers.forEach(exchange.getResponseHeaders()::set);
            exchange.getResponseHeaders().set("Content-Type", isPage ? "text/html" : MediaTypeFactory.getMediaType(asset).orElseThrow().toString());
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
        }
    }
}
