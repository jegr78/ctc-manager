package org.ctc.discord.picks;

import java.util.function.Consumer;

public interface PickGatewayTransport {
    Session connect(String botToken, String guildId, Consumer<PickGatewayInteraction> receiver);
    interface Session {
        ConnectionState state();
        void close();
    }
    /** Connecting again with the same settings cannot succeed. */
    final class NotRetryableException extends IllegalStateException {
        public NotRetryableException(String message) { super(message); }
    }
    enum ConnectionState { CONNECTING, CONNECTED, RECONNECTING, STOPPED }
}
