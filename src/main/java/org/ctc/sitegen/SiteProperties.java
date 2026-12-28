package org.ctc.sitegen;

import java.time.Duration;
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
    private String youtubeChannelUrl = "https://www.youtube.com/@CommunityTeamCup";
    private String youtubeVideoId = "";
    private Calendar calendar = new Calendar();

    /** The public website URL without a trailing slash; null when none is configured. */
    public String publicRoot() {
        return publicBaseUrl == null || publicBaseUrl.isBlank() ? null : publicBaseUrl.strip().replaceAll("/+$", "");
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
