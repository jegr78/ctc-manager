package org.ctc.domain.model;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.regex.Pattern;
import org.ctc.domain.exception.CommunityLinkException;

/** The checked name and address of a community link, in the form the app stores. */
public record CommunityLinkValues(String name, String url) {

    public static final int MAX_NAME = 80;

    private static final Pattern UNSTORABLE = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\s]]");

    /** A {@link CommunityLinkException} carries one message per refused field. */
    public static CommunityLinkValues of(String name, String url) {
        var errors = new LinkedHashMap<String, String>();
        String label = name == null ? "" : UNSTORABLE.matcher(name).replaceAll("").strip().replaceAll("\\s+", " ");
        if (label.isEmpty()) errors.put("name", "Enter a name.");
        else if (label.length() > MAX_NAME) errors.put("name", "The name can have at most " + MAX_NAME + " characters.");
        String typed = url == null ? "" : url.strip();
        String address = WebAddress.parse(typed, WebAddress.HTTP_OR_HTTPS).orElse(null);
        if (typed.isEmpty()) errors.put("url", "Enter the web address.");
        else if (address == null) errors.put("url", "This is not a valid web address. " + (WebAddress.hasAmbiguousHost(typed) ? WebAddress.AMBIGUOUS_HOST
                : "Enter one http or https link without a user name, with at most " + WebAddress.MAX_LENGTH + " characters once special characters are encoded."));
        if (!errors.isEmpty()) throw new CommunityLinkException(errors);
        return new CommunityLinkValues(label, address);
    }

    /** Equal for two addresses that count as the same link; MariaDB compares them without regard to case too. */
    public static String key(String url) {
        return url.toLowerCase(Locale.ROOT);
    }
}
