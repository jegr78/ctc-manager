package org.ctc.publicweb;

import jakarta.servlet.http.HttpServletRequest;

/** The parts of the application that strangers reach without a login; their failures never show an admin page. */
public enum PublicArea {
    LIVE("/live", null), SIGNUP("/signup", "POST");

    private final String root;
    private final String methodWithBody;

    PublicArea(String root, String methodWithBody) {
        this.root = root;
        this.methodWithBody = methodWithBody;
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

    /** Whether a request may carry a body: only the one method of an area, and only at its root. */
    static boolean acceptsBody(HttpServletRequest request) {
        for (var area : values()) if (request.getMethod().equals(area.methodWithBody) && RequestPath.isExactly(area.root, request)) return true;
        return false;
    }
}
