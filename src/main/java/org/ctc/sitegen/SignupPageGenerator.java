package org.ctc.sitegen;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.ctc.sitegen.model.SignupPageView;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.Context;

/**
 * Writes {@code signup.html}, which asks the application for the state of the signups and sends the form there. The page
 * does not depend on a season, so opening and closing signups needs no new publication.
 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(SignupPageProperties.class)
public class SignupPageGenerator {

    private static final List<SignupPageView.Color> COLORS = List.of(new SignupPageView.Color("primary", "Primary"),
            new SignupPageView.Color("secondary", "Secondary"), new SignupPageView.Color("accent", "Accent"));

    private static final List<SignupPageView.Role> ROLES = List.of(
            new SignupPageView.Role("MANAGER", "Team managers", "Team manager", true),
            new SignupPageView.Role("STEWARD", "Team stewards", "Team steward", true),
            new SignupPageView.Role("BROADCASTER", "Broadcasters", "Broadcaster", false));

    private final SignupPageProperties signup;
    private final SiteProperties site;
    private final TemplateWriter writer;

    /** Writes the page unless the application has no public address. */
    public void generate(Path outRoot, String activeSeasonId, String activeSeasonName, SiteGeneratorService.GenerationResult result)
            throws IOException {
        String endpoint = signup.endpoint();
        if (endpoint == null) {
            if (signup.isConfigured()) {
                result.addWarning("The signup page is missing, because ctc.signup.public-base-url is not an address like https://app.example.org");
            }
            return;
        }
        warnAboutBlockedRequests(endpoint, result);
        if (signup.hasUnusableInvitation()) {
            result.addWarning("The signup page links no Discord server, because ctc.signup.discord-invite-url is not a web address");
        }
        var view = new SignupPageView(endpoint, signup.invitation(), COLORS, ROLES);
        var context = new Context(Locale.ENGLISH);
        context.setVariable("signup", view);
        context.setVariable("contentPolicy", view.contentPolicy());
        context.setVariable("currentPage", "signup");
        context.setVariable("breadcrumbCurrent", "Team signup");
        writer.write("site/signup", context, outRoot.resolve("signup.html"), outRoot, activeSeasonId, activeSeasonName);
        result.incrementPages();
    }

    private void warnAboutBlockedRequests(String endpoint, SiteGeneratorService.GenerationResult result) {
        String website = site.publicRoot();
        if (website == null) {
            result.addWarning("The signup page cannot send signups, because ctc.site.public-base-url does not name the website");
        } else if (website.startsWith("https:") && endpoint.startsWith("http:")) {
            result.addWarning("The signup page cannot send signups, because the website uses https and ctc.signup.public-base-url does not");
        }
    }
}
