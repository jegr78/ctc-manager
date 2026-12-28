package org.ctc.sitegen.model;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.ctc.domain.model.CommunityLink;
import org.ctc.domain.model.WebAddress;

/** A card on the public links page. */
public record SiteLink(String name, String url) {

    private static final Map<String, String> ICONS = Map.of("youtube.com", "youtube", "youtu.be", "youtube",
            "discord.gg", "discord", "discord.com", "discord");

    /** Leaves out stored text that is no web address; the data audit reports it. */
    public static List<SiteLink> of(List<CommunityLink> links) {
        return links.stream().filter(link -> WebAddress.parse(link.getUrl(), WebAddress.HTTP_OR_HTTPS).isPresent())
                .map(link -> new SiteLink(link.getName(), link.getUrl())).toList();
    }

    /** The glyph of the service behind the link, chosen by its host; "external" for every other address. */
    public String getIcon() {
        String host;
        try {
            host = url == null ? null : URI.create(url.strip()).getHost();
        } catch (IllegalArgumentException notAnAddress) {
            host = null;
        }
        if (host == null) return "external";
        String site = host.toLowerCase(Locale.ROOT);
        return ICONS.entrySet().stream().filter(icon -> site.equals(icon.getKey()) || site.endsWith("." + icon.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse("external");
    }
}
