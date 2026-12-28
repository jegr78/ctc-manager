package org.ctc.publicweb;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;

/**
 * Refuses public requests that carry a body, because Tomcat parses an uploaded form whatever the method is. A filter
 * comes too late for this: it cannot keep Tomcat from reading the rest of a refused body on the request's thread.
 */
class PublicRequestValve extends ValveBase {

    PublicRequestValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        // No proxy in front of the application sets it, and Spring would take the client's value into every address.
        request.getCoyoteRequest().getMimeHeaders().removeHeader("X-Forwarded-Prefix");
        if (hasBody(request) && PublicArea.any(request)) {
            request.getCoyoteRequest().action(ActionCode.DISABLE_SWALLOW_INPUT, null);
            BareResponse.write(response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        getNext().invoke(request, response);
    }

    private static boolean hasBody(Request request) {
        return request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null;
    }
}
