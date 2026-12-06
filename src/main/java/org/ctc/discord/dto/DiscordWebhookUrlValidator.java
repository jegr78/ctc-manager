package org.ctc.discord.dto;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.regex.Pattern;
import org.ctc.discord.DiscordHostValidator;
import org.springframework.beans.factory.annotation.Autowired;

public class DiscordWebhookUrlValidator implements ConstraintValidator<DiscordWebhookUrl, String> {

    private static final Pattern DISCORD =
            Pattern.compile("^https://(?:discord|discordapp)\\.com(?:/api)?(?:/v\\d+)?/webhooks/\\d+/[A-Za-z0-9_-]+(?:\\?.*)?$");
    private static final Pattern WEBHOOK_PATH = Pattern.compile("^(?:/api)?(?:/v\\d+)?/webhooks/\\d+/[A-Za-z0-9_-]+$");
    private static final Set<String> DISCORD_HOSTS = Set.of("discord.com", "discordapp.com");

    private final DiscordHostValidator hosts;

    public DiscordWebhookUrlValidator() {
        this(new DiscordHostValidator("discord.com"));
    }

    @Autowired
    public DiscordWebhookUrlValidator(DiscordHostValidator hosts) {
        this.hosts = hosts;
    }

    @Override
    public boolean isValid(String url, ConstraintValidatorContext context) {
        if (url == null || url.isEmpty() || DISCORD.matcher(url).matches()) return true;
        try {
            var uri = new URI(url);
            var host = uri.getHost();
            return host != null && !DISCORD_HOSTS.contains(host.toLowerCase()) && hosts.allows(host)
                    && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getRawPath() != null && WEBHOOK_PATH.matcher(uri.getRawPath()).matches();
        } catch (URISyntaxException e) {
            return false;
        }
    }
}
