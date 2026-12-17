package org.ctc.sitegen;

import java.nio.file.Path;

/** Absolute public URLs of one generated page and its link preview image. */
public record SiteShare(String pageUrl, String imageUrl) {

    static final String IMAGE = "assets/img/ctc-share.png";

    /** Null when no public base URL is configured, because relative URLs cannot be shared. */
    public static SiteShare of(String publicBaseUrl, Path outRoot, Path outputFile) {
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) return null;
        String base = publicBaseUrl.strip();
        if (!base.endsWith("/")) base += "/";
        String page = outRoot.toAbsolutePath().normalize()
                .relativize(outputFile.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return new SiteShare(base + page, base + IMAGE);
    }
}
