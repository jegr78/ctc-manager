package org.ctc.publicweb;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import org.apache.coyote.InputBuffer;
import org.apache.tomcat.util.net.ApplicationBufferHandler;

/** Reads a request body only for a limited time, because the server's own timeout starts anew with every byte. */
final class TimedBody implements InputBuffer {

    private final InputBuffer body;
    private final long end;

    TimedBody(InputBuffer body, Duration limit) {
        this.body = body;
        this.end = System.nanoTime() + limit.toNanos();
    }

    @Override
    public int doRead(ApplicationBufferHandler handler) throws IOException {
        if (System.nanoTime() - end > 0) throw new SocketTimeoutException("The request body takes too long");
        return body.doRead(handler);
    }

    @Override
    public int available() {
        return body.available();
    }
}
