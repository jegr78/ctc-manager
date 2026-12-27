package org.ctc.sitegen;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "ctc.site")
public class SiteProperties {

    private String outputDir;
    /** Public website URL used for links outside the site, such as Discord stats; empty means no links. */
    private String publicBaseUrl;
    private boolean includeTestSeasons;
    private List<LinkEntry> links = new ArrayList<>();
    private String youtubeChannelUrl = "https://www.youtube.com/@CommunityTeamCup";
    private String youtubeVideoId = "";
    private Calendar calendar = new Calendar();

    /** The public website URL without a trailing slash; null when none is configured. */
    public String publicRoot() {
        return publicBaseUrl == null || publicBaseUrl.isBlank() ? null : publicBaseUrl.strip().replaceAll("/+$", "");
    }

    @Getter
    @Setter
    public static class LinkEntry {
        private static final java.util.Map<String, String> ICONS = java.util.Map.of("youtube.com", "youtube", "youtu.be", "youtube",
                "discord.gg", "discord", "discord.com", "discord");
        private String name;
        private String url;

        /** The glyph of the service behind the link, chosen by its host; "external" for every other address. */
        public String getIcon() {
            String host;
            try {
                host = url == null ? null : java.net.URI.create(url.strip()).getHost();
            } catch (IllegalArgumentException notAnAddress) {
                host = null;
            }
            if (host == null) return "external";
            String name = host.toLowerCase(java.util.Locale.ROOT);
            return ICONS.entrySet().stream().filter(icon -> name.equals(icon.getKey()) || name.endsWith("." + icon.getKey()))
                    .map(java.util.Map.Entry::getValue).findFirst().orElse("external");
        }
    }

    @Getter
    @Setter
    public static class Calendar {
        private boolean enabled = true;
        private String icsUrl;
        private String subscribeUrl;
        private Duration defaultDuration = Duration.ofMinutes(90);

        public boolean isActive() {
            return enabled && icsUrl != null && (startsWith("http://") || startsWith("https://"));
        }

        private boolean startsWith(String scheme) {
            return icsUrl.regionMatches(true, 0, scheme, 0, scheme.length());
        }

        public String webcalUrl() {
            int scheme = icsUrl.indexOf("://");
            return "webcal" + icsUrl.substring(scheme);
        }
    }
}
