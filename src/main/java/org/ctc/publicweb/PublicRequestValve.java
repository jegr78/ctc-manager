package org.ctc.publicweb;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.apache.coyote.ActionCode;

/**
 * Refuses public requests that carry a body where none belongs, because Tomcat parses an uploaded form whatever the
 * method is, and bounds the number and the duration of the others. A filter comes too late for this: it cannot keep
 * Tomcat from reading the rest of a refused body on the request's thread.
 */
class PublicRequestValve extends ValveBase {

    /** A small part of the server's 200 threads, so slow uploads leave the admin alone. */
    static final int MAX_BODIES = 20;

    private final Duration bodyTimeLimit;
    private final Semaphore bodies = new Semaphore(MAX_BODIES);

    PublicRequestValve(Duration bodyTimeLimit) {
        super(true);
        this.bodyTimeLimit = bodyTimeLimit;
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        // No proxy in front of the application sets it, and Spring would take the client's value into every address.
        request.getCoyoteRequest().getMimeHeaders().removeHeader("X-Forwarded-Prefix");
        if (!hasBody(request) || !PublicArea.any(request)) {
            getNext().invoke(request, response);
        } else if (!PublicArea.acceptsBody(request)) {
            refuse(request, response, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
        } else if (!bodies.tryAcquire()) {
            refuse(request, response, HttpServletResponse.SC_SERVICE_UNAVAILABLE);
        } else {
            try {
                invokeWithBody(request, response);
            } finally {
                bodies.release();
            }
        }
    }

    private static boolean hasBody(Request request) {
        return request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null;
    }

    private static void refuse(Request request, Response response, int status) throws IOException {
        leaveUnread(request);
        BareResponse.write(response, status);
    }

    private void invokeWithBody(Request request, Response response) throws IOException, ServletException {
        var received = request.getCoyoteRequest();
        var body = received.getInputBuffer();
        received.setInputBuffer(new TimedBody(body, bodyTimeLimit));
        // Announced, because a proxy would send its next request into a connection that ends unread.
        response.setHeader("Connection", "close");
        boolean answered = false;
        try {
            getNext().invoke(request, response);
            answered = !request.isAsync();
        } finally {
            received.setInputBuffer(body);
            var read = new AtomicBoolean();
            received.action(ActionCode.REQUEST_BODY_FULLY_READ, read);
            if (!read.get()) {
                // Sent first, because the server turns an answer it has not sent into an error.
                if (answered) response.flushBuffer();
                leaveUnread(request);
            }
        }
    }

    /** Ends the connection after the answer instead of reading the rest of the body. */
    private static void leaveUnread(Request request) {
        request.getCoyoteRequest().action(ActionCode.DISABLE_SWALLOW_INPUT, null);
    }
}
