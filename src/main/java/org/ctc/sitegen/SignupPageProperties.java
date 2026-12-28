package org.ctc.sitegen;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where the static signup page finds the application, and the invitation to the Discord server it links to. */
@ConfigurationProperties(prefix = "ctc.signup")
public record SignupPageProperties(String publicBaseUrl, String discordInviteUrl) {

    /** The public address of the signup requests; null without a usable base address, and then there is no page. */
    public String endpoint() {
        var address = webAddress(publicBaseUrl);
        if (address == null || address.getUserInfo() != null || address.getQuery() != null || address.getFragment() != null) return null;
        // Either would end the address in the content policy of the page.
        if (address.toString().contains(";") || address.toString().contains(",")) return null;
        return address.toString().replaceAll("/+$", "") + "/signup";
    }

    boolean isConfigured() {
        return publicBaseUrl != null && !publicBaseUrl.isBlank();
    }

    boolean hasUnusableInvitation() {
        return discordInviteUrl != null && !discordInviteUrl.isBlank() && invitation() == null;
    }

    /** The address of the invitation, or null without a usable one. */
    public String invitation() {
        var address = webAddress(discordInviteUrl);
        return address == null ? null : address.toString();
    }

    private static URI webAddress(String value) {
        if (value == null) return null;
        try {
            var address = URI.create(value.strip());
            boolean web = "https".equalsIgnoreCase(address.getScheme()) || "http".equalsIgnoreCase(address.getScheme());
            return web && address.getHost() != null ? address : null;
        } catch (IllegalArgumentException notAnAddress) {
            return null;
        }
    }
}
