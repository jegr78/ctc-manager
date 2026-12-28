package org.ctc.domain.model;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.regex.Pattern;
import org.ctc.domain.exception.CommunityLinkException;

/** The checked name and address of a community link, in the form the app stores. */
public record CommunityLinkValues(String name, String url) {

    public static final int MAX_NAME = 80;

    public static final int MAX_SORT_INDEX = 100_000;

    private static final Pattern REMOVED = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\s]]|[\\x{61C}\\x{200E}\\x{200F}\\x{202A}-\\x{202E}\\x{2066}-\\x{2069}]");
    /** Without the letters and the symbol that Unicode defines as blank. */
    private static final Pattern VISIBLE = Pattern.compile("[\\p{L}\\p{N}\\p{P}\\p{S}&&[^\\x{115F}\\x{1160}\\x{3164}\\x{FFA0}\\x{2800}]]");

    /** A {@link CommunityLinkException} carries one message per refused field. */
    public static CommunityLinkValues of(String name, String url) {
        var errors = new LinkedHashMap<String, String>();
        String label = name == null ? "" : REMOVED.matcher(name).replaceAll("").strip().replaceAll("\\s+", " ");
        if (!VISIBLE.matcher(label).find()) errors.put("name", "Enter a name.");
        else if (label.length() > MAX_NAME) errors.put("name", "The name can have at most " + MAX_NAME + " characters.");
        String typed = url == null ? "" : url.strip();
        String address = WebAddress.parse(typed, WebAddress.HTTP_OR_HTTPS).orElse(null);
        if (typed.isEmpty()) errors.put("url", "Enter the web address.");
        else if (address == null) errors.put("url", "This is not a valid web address. " + (WebAddress.hasAmbiguousHost(typed) ? WebAddress.AMBIGUOUS_HOST
                : "Enter one http or https link without a user name, with at most " + WebAddress.MAX_LENGTH + " characters once special characters are encoded."));
        if (!errors.isEmpty()) throw new CommunityLinkException(errors);
        return new CommunityLinkValues(label, address);
    }

    public static boolean isSortIndex(int value) {
        return value >= 0 && value <= MAX_SORT_INDEX;
    }

    /** Equal for two addresses that count as the same link; MariaDB compares them without regard to case too. */
    public static String key(String url) {
        return url.toLowerCase(Locale.ROOT);
    }
}
