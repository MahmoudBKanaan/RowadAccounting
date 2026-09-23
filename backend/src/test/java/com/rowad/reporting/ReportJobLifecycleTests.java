package com.rowad.reporting;

import com.rowad.identity.AuthorizationPolicy;
import com.rowad.operations.BusinessRuleException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReportJobLifecycleTests {
    @TempDir Path directory;

    @Test
    void downloadRechecksCurrentActorGrantRequesterExpiryAndArtifact() throws Exception {
        UUID requester = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        AuthorizationPolicy policy = mock(AuthorizationPolicy.class);
        ReportJobRepository repository = mock(ReportJobRepository.class);
        ReportArtifactStore store = new ReportArtifactStore(directory.toString());
        ReportJobService service = new ReportJobService(policy, repository, store);
        AuthorizationPolicy.Actor actor = new AuthorizationPolicy.Actor(requester,
                Set.of("reports.export"), false);
        when(policy.currentActor()).thenReturn(actor);
        byte[] data = "%PDF-1.7\nready\n".getBytes();
        Path file = store.destination(key, "application/pdf");
        Files.write(file, data);
        ReportJobRepository.View ready = new ReportJobRepository.View(job, requester,
                "order-register", "READY", 100, 1, null, Instant.now(), Instant.now(),
                Instant.now(), Instant.now().plus(1, ChronoUnit.HOURS), key,
                "application/pdf", data.length, "0".repeat(64), 1);
        when(repository.view(job, requester)).thenReturn(ready);
        assertEquals(file, service.download(job).file());
        assertEquals(100, service.status(job).progressPct());

        doThrow(new AccessDeniedException("role removed")).when(policy).requireReportExport(actor);
        assertThrows(AccessDeniedException.class, () -> service.download(job));
        assertThrows(AccessDeniedException.class, () -> service.status(job));
        verify(repository, times(2)).view(job, requester);

        reset(policy);
        when(policy.currentActor()).thenThrow(
                new AuthenticationCredentialsNotFoundException("session revoked"));
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> service.download(job));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void otherRequesterAndExpiredArtifactAreUnavailable() throws Exception {
        UUID requester = UUID.randomUUID();
        UUID job = UUID.randomUUID();
        AuthorizationPolicy policy = mock(AuthorizationPolicy.class);
        ReportJobRepository repository = mock(ReportJobRepository.class);
        ReportJobService service = new ReportJobService(policy, repository,
                new ReportArtifactStore(directory.toString()));
        when(policy.currentActor()).thenReturn(new AuthorizationPolicy.Actor(requester,
                Set.of("reports.export"), false));
        assertEquals("REPORT_JOB_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> service.status(job)).code());
        verify(repository).view(job, requester);

        when(repository.view(job, requester)).thenReturn(new ReportJobRepository.View(
                job, requester, "order-register", "READY", 100, 1, null,
                Instant.now(), Instant.now(), Instant.now().minusSeconds(90),
                Instant.now().minusSeconds(1), UUID.randomUUID(), "application/pdf", 10,
                "0".repeat(64), 1));
        assertEquals("EXPIRED", service.status(job).state());
        assertNull(service.status(job).downloadUrl());
        assertEquals("REPORT_FILE_NOT_FOUND", assertThrows(BusinessRuleException.class,
                () -> service.download(job)).code());
    }

    @Test
    void cleanupRemovesOnlyOldOwnedUnreferencedFiles() throws Exception {
        ReportArtifactStore store = new ReportArtifactStore(directory.toString());
        ReportJobRepository jobs = mock(ReportJobRepository.class);
        UUID stale = UUID.randomUUID();
        UUID protectedKey = UUID.randomUUID();
        Path staleFile = store.destination(stale, "application/pdf");
        Path protectedFile = store.destination(protectedKey, "application/zip");
        Path unrelated = directory.resolve("invoice-" + UUID.randomUUID() + ".pdf");
        Path partial = directory.resolve("rowad-report-" + UUID.randomUUID()
                + "-123456789.partial");
        Path activePartial = directory.resolve("rowad-report-" + protectedKey
                + "-987654321.partial");
        for (Path file : new Path[] {staleFile, protectedFile, unrelated, partial, activePartial}) {
            Files.writeString(file, "sample");
            Files.setLastModifiedTime(file, FileTime.from(
                    Instant.now().minus(25, ChronoUnit.HOURS)));
        }
        when(jobs.isReferenced(protectedKey)).thenReturn(true);
        assertEquals(2, store.cleanupOrphans(jobs, 10));
        assertFalse(Files.exists(staleFile));
        assertFalse(Files.exists(partial));
        assertTrue(Files.exists(protectedFile));
        assertTrue(Files.exists(activePartial));
        assertTrue(Files.exists(unrelated));
    }
}
