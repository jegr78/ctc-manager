package org.ctc.sitegen;

import java.nio.file.Path;

/** Absolute public URLs of one generated page and its link preview image. */
public record SiteShare(String pageUrl, String imageUrl) {

    static final String IMAGE = "assets/img/ctc-share.png";

    /** Null without {@link SiteProperties#publicRoot()}, because relative URLs cannot be shared. */
    public static SiteShare of(String publicRoot, Path outRoot, Path outputFile) {
        if (publicRoot == null) return null;
        String base = publicRoot + "/";
        String page = outRoot.toAbsolutePath().normalize()
                .relativize(outputFile.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return new SiteShare(base + page, base + IMAGE);
    }
}
