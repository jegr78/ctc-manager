package org.ctc.sim;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.function.Function;

/** Address rules of the simulation: loopback, and the stand-in on the simulation's private network. */
final class SimulationNetwork {

    private SimulationNetwork() {
    }

    static boolean privateAddress(InetAddress address) {
        return address.isSiteLocalAddress()
                || address instanceof Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc;
    }

    static boolean allowedCaller(String remoteAddress, String standinHost, Function<String, InetAddress[]> resolver) {
        InetAddress caller;
        try {
            caller = InetAddress.ofLiteral(remoteAddress);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (caller.isLoopbackAddress()) return true;
        if (standinHost == null || standinHost.isBlank()) return false;
        try {
            for (var address : resolver.apply(standinHost)) {
                if (address.equals(caller)) return true;
            }
        } catch (RuntimeException e) {
            return false;
        }
        return false;
    }

    static InetAddress[] resolve(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}
