package org.ctc.publicweb;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/** The parts of the application that strangers reach without a login; their failures never show an admin page. */
public enum PublicArea {
    LIVE("/live"), SIGNUP("/signup");

    private static final Pattern PATH_PARAMETERS = Pattern.compile(";[^/]*");
    private static final Pattern ESCAPE = Pattern.compile("%([0-9a-fA-F]{2})");
    private static final Pattern SLASHES = Pattern.compile("/{2,}");

    private final String root;

    PublicArea(String root) {
        this.root = root;
    }

    /** Whether the client's address leads here however it is written, also when the server refuses to resolve it. */
    public boolean covers(HttpServletRequest request) {
        return RequestPath.leadsTo(root, request);
    }

    static boolean any(HttpServletRequest request) {
        for (var area : values()) if (area.covers(request)) return true;
        return false;
    }

    /** The same for another address, such as the one an error dispatch comes from. */
    static boolean any(HttpServletRequest request, String uri) {
        for (var area : values()) if (RequestPath.leadsTo(area.root, request, uri)) return true;
        return false;
    }
}
