package com.rowad.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProxyClientAddressTests {
    @Test void resolvesOnlyAnExplicitlyTrustedProxyName() {
        assertEquals("192.168.1.20", ProxyClientAddress.resolve("127.0.0.1", "192.168.1.20", Set.of("localhost")));
        assertEquals("192.168.1.21", ProxyClientAddress.resolve("127.0.0.1", "192.168.1.21", Set.of("localhost")));
    }
    @Test void directClientsCannotSpoofTheAuditOrThrottleAddress() {
        assertEquals("192.168.1.20", ProxyClientAddress.resolve("192.168.1.20", "192.168.1.21", Set.of("127.0.0.1")));
    }
    @Test void rejectsInvalidAddressesEvenFromTrustedPeers() {
        for (String header : new String[]{"example.com", "999.1.1.1", "192.168.1.1,192.168.1.2", "1", "::g"}) {
            assertEquals("127.0.0.1", ProxyClientAddress.resolve("127.0.0.1", header, Set.of("127.0.0.1")));
        }
        assertEquals("unknown", ProxyClientAddress.resolve(null, "192.168.1.1", Set.of("localhost")));
    }
}
