package org.ctc.publicweb;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.util.StringUtils;

/** Recognises where an address leads however it is written, also when the server refuses to resolve it. */
public final class RequestPath {

    private static final Pattern PATH_PARAMETERS = Pattern.compile(";[^/]*");
    private static final Pattern ESCAPE = Pattern.compile("%([0-9a-fA-F]{2})");
    private static final Pattern PARENTS = Pattern.compile("^(?:/\\.\\.)+(?=/|$)");
    private static final Pattern SLASHES = Pattern.compile("/{2,}");

    private RequestPath() {
    }

    /**
     * Whether the address the client sent is the root or lies below it.
     *
     * @param root an ASCII path such as {@code /live}
     */
    public static boolean leadsTo(String root, HttpServletRequest request) {
        return leadsTo(root, request, innermost(request).getRequestURI());
    }

    /**
     * Whether an address of this application is the root or lies below it.
     *
     * @param uri the address as the client sent it
     */
    static boolean leadsTo(String root, HttpServletRequest request, String uri) {
        if (uri == null) return false;
        return isWithin(root, withoutContext(request, uri)) || isWithin(root, resolved(request, uri));
    }

    private static String withoutContext(HttpServletRequest request, String uri) {
        String path = decoded(uri);
        String contextPath = innermost(request).getContextPath();
        return contextPath != null && path.startsWith(contextPath) ? path.substring(contextPath.length()) : path;
    }

    /** The path without dot segments; like the server, it ignores those that lead above the top. */
    private static String resolved(HttpServletRequest request, String uri) {
        return PARENTS.matcher(StringUtils.cleanPath(withoutContext(request, uri))).replaceFirst("");
    }

    /** Whether the address the client sent is the root itself. */
    static boolean isExactly(String root, HttpServletRequest request) {
        return resolved(request, innermost(request).getRequestURI()).equals(root);
    }

    /** The request as the server received it, because a forwarded-header filter takes a prefix from the client. */
    static HttpServletRequest innermost(HttpServletRequest request) {
        ServletRequest current = request;
        while (current instanceof ServletRequestWrapper wrapper) current = wrapper.getRequest();
        return current instanceof HttpServletRequest innermost ? innermost : request;
    }

    private static boolean isWithin(String root, String path) {
        return path.equals(root) || path.startsWith(root + "/");
    }

    /** Never fails: a malformed escape stays as it is, and single bytes are enough to recognise an ASCII root. */
    private static String decoded(String uri) {
        String withoutParameters = PATH_PARAMETERS.matcher(uri).replaceAll("");
        String characters = ESCAPE.matcher(withoutParameters)
                .replaceAll(escape -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(escape.group(1), 16))));
        return SLASHES.matcher(characters).replaceAll("/");
    }
}
