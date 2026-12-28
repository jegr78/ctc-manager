package org.ctc.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.ctc.sitegen.SignupPageGenerator;
import org.ctc.sitegen.SignupPageProperties;
import org.ctc.sitegen.SiteGeneratorService;
import org.ctc.sitegen.SiteProperties;
import org.ctc.sitegen.TemplateWriter;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaTypeFactory;
import org.springframework.util.FileSystemUtils;
import org.thymeleaf.TemplateEngine;

/** The generated signup page with its assets on an origin of its own, below {@code /ctc/}. */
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
        server.createContext("/ctc/", this::serve);
        server.start();
    }

    /** Writes the page for an application on this port; the only origin it admits is {@code localhost}. */
    public void generate(TemplateEngine templates, int applicationPort) throws IOException {
        var signup = new SignupPageProperties("http://localhost:" + applicationPort, INVITATION);
        var site = new SiteProperties();
        site.setPublicBaseUrl(address());
        new SignupPageGenerator(signup, site, new TemplateWriter(templates, null, site, signup)).generate(files, null, null, new SiteGeneratorService.GenerationResult());
        Files.copy(files.resolve("signup.html"), files.resolve("index.html"), StandardCopyOption.REPLACE_EXISTING);
        FileSystemUtils.copyRecursively(new ClassPathResource("static/site").getFile().toPath(), files.resolve("assets"));
    }

    public Path directory() {
        return files;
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

    private void serve(HttpExchange exchange) throws IOException {
        try (exchange) {
            var file = files.resolve(exchange.getRequestURI().getPath().substring("/ctc/".length())).normalize();
            if (!file.startsWith(files) || !Files.isRegularFile(file)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            byte[] content = Files.readAllBytes(file);
            exchange.getResponseHeaders().set("Content-Type", MediaTypeFactory.getMediaType(file.toString()).orElseThrow().toString());
            exchange.sendResponseHeaders(200, content.length);
            exchange.getResponseBody().write(content);
        }
    }
}
