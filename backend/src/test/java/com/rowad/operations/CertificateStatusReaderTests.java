package com.rowad.operations;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class CertificateStatusReaderTests {
    @TempDir Path root;
    private static final Instant NOW = Instant.parse("2026-10-08T15:00:00Z");
    private CertificateStatusReader reader() { return new CertificateStatusReader(
            root.resolve("rowad-backup-status.properties").toString(), Clock.fixed(NOW, ZoneOffset.UTC)); }
    private Path file() { return root.resolve("rowad-certificate-status.properties"); }
    private String inspected(Instant at, Instant leafStart, Instant leafEnd, Instant caStart, Instant caEnd) {
        return "schemaVersion=1\nmeasuredAtUtc=" + at + "\nstate=INSPECTED\nserverNotBeforeUtc="
                + leafStart + "\nserverNotAfterUtc=" + leafEnd + "\ncaNotBeforeUtc=" + caStart
                + "\ncaNotAfterUtc=" + caEnd + "\n";
    }
    private String valid(Instant at) { return inspected(at, NOW.minusSeconds(86400),
            NOW.plusSeconds(86400L * 100), NOW.minusSeconds(86400L * 100), NOW.plusSeconds(86400L * 400)); }

    @Test void currentPublicExpiryDoesNotClaimServedCertificateOrClientTrust() throws Exception {
        Files.writeString(file(), valid(NOW));
        var state = reader().read();
        assertEquals("CURRENT", state.availability());
        assertEquals("OK", state.state());
        assertFalse(state.servedCertificateVerified());
        assertFalse(state.clientTrustVerified());
        assertEquals("LOCAL_CERTIFICATE_FILES_ONLY", state.scope());
    }

    @Test void exactOneHourIsCurrentButOlderIsStale() throws Exception {
        Files.writeString(file(), valid(NOW.minusSeconds(3600)));
        assertEquals("CURRENT", reader().read().availability());
        Files.writeString(file(), valid(NOW.minusSeconds(3601)));
        assertEquals("STALE", reader().read().availability());
    }

    @Test void expiryIsRecomputedInsteadOfTrustingThePreviouslyPublishedState() throws Exception {
        Files.writeString(file(), inspected(NOW.minusSeconds(1800), NOW.minusSeconds(86400), NOW,
                NOW.minusSeconds(86400L * 100), NOW.plusSeconds(86400L * 400)));
        assertEquals("EXPIRED", reader().read().state());
        Files.writeString(file(), inspected(NOW, NOW.plusSeconds(1), NOW.plusSeconds(86400L * 100),
                NOW.minusSeconds(86400), NOW.plusSeconds(86400L * 400)));
        assertEquals("NOT_YET_VALID", reader().read().state());
    }

    @Test void renewalBoundariesIncludeThirtyAndNinetyDays() throws Exception {
        Files.writeString(file(), inspected(NOW, NOW.minusSeconds(1), NOW.plusSeconds(86400L * 30),
                NOW.minusSeconds(86400), NOW.plusSeconds(86400L * 400)));
        assertEquals("RENEWAL_DUE", reader().read().state());
        Files.writeString(file(), inspected(NOW, NOW.minusSeconds(1), NOW.plusSeconds(86400L * 80),
                NOW.minusSeconds(86400), NOW.plusSeconds(86400L * 90)));
        assertEquals("CA_ROLLOVER_DUE", reader().read().state());
    }

    @Test void malformedMissingOversizedOrFutureMeasurementsAreNeverHealthy() throws Exception {
        assertEquals("UNAVAILABLE", reader().read().availability());
        assertEquals("NOT_CONFIGURED", new CertificateStatusReader("", Clock.systemUTC()).read().availability());
        for (String input : new String[]{valid(NOW) + "state=OK\n", valid(NOW) + "secretPath=C:/private\n",
                valid(NOW.plusSeconds(121)), valid(NOW).replace("schemaVersion=1", "schemaVersion=2"),
                valid(NOW).replace("state=INSPECTED", "state=OK"), "x".repeat(769),
                "schemaVersion=1\nmeasuredAtUtc=" + NOW + "\nstate=INSPECTED\n",
                inspected(NOW, NOW, NOW.minusSeconds(1), NOW.minusSeconds(100), NOW.plusSeconds(500)),
                inspected(NOW, NOW.minusSeconds(1), NOW.plusSeconds(1000), NOW.minusSeconds(100), NOW.plusSeconds(500))}) {
            Files.writeString(file(), input);
            assertEquals("UNAVAILABLE", reader().read().availability());
            assertEquals("UNKNOWN", reader().read().state());
            assertNull(reader().read().serverNotAfterUtc());
        }
    }

    @Test void missingLocalCertificatesRemainMissingEvenWithAFreshMeasurement() throws Exception {
        Files.writeString(file(), "schemaVersion=1\nmeasuredAtUtc=" + NOW + "\nstate=MISSING\n");
        assertEquals("CURRENT", reader().read().availability());
        assertEquals("MISSING", reader().read().state());
        assertNull(reader().read().serverNotAfterUtc());
    }
}
