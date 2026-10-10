package com.rowad.identity;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;

/** Trust is established from the socket peer; forwarded values never undergo DNS lookup. */
public final class ProxyClientAddress {
    private ProxyClientAddress() {}

    public static String resolve(String peer, String forwarded, Set<String> proxies) {
        if (literal(forwarded) && trusted(peer, proxies)) return forwarded.toLowerCase(Locale.ROOT);
        return peer == null ? "unknown" : peer.toLowerCase(Locale.ROOT);
    }

    private static boolean trusted(String peer, Set<String> proxies) {
        if (peer == null) return false;
        for (String proxy : proxies) {
            if (proxy.equalsIgnoreCase(peer)) return true;
            try {
                // Compose assigns web a dynamic address. Only configured proxy
                // names are resolved, never data submitted by a browser.
                for (InetAddress address : InetAddress.getAllByName(proxy)) {
                    if (address.getHostAddress().equalsIgnoreCase(peer)) return true;
                }
            } catch (UnknownHostException unavailable) { /* fail closed */ }
        }
        return false;
    }

    private static boolean literal(String value) {
        if (value == null || value.length() > 45 || !value.matches("[0-9a-fA-F:.]+")) return false;
        if (value.contains(":")) {
            try { InetAddress.getByName(value); return true; }
            catch (UnknownHostException invalid) { return false; }
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) return false;
        }
        return true;
    }
}
