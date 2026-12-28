package org.ctc.publicweb;

import jakarta.servlet.http.HttpServletRequest;

/** The parts of the application that strangers reach without a login; their failures never show an admin page. */
public enum PublicArea {
    LIVE("/live"), SIGNUP("/signup");

    private final String root;

    PublicArea(String root) {
        this.root = root;
    }

    public boolean covers(HttpServletRequest request) {
        return covers(request.getRequestURI(), request.getContextPath());
    }

    static boolean any(HttpServletRequest request) {
        return any(request.getRequestURI(), request.getContextPath());
    }

    static boolean any(String uri, String contextPath) {
        for (var area : values()) if (area.covers(uri, contextPath)) return true;
        return false;
    }

    private boolean covers(String uri, String contextPath) {
        if (uri == null) return false;
        var path = contextPath != null && uri.startsWith(contextPath) ? uri.substring(contextPath.length()) : uri;
        return path.equals(root) || path.startsWith(root + "/") || path.startsWith(root + ";");
    }
}
