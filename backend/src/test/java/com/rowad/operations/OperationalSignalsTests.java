package com.rowad.operations;

import com.rowad.documents.DocumentPdfRenderer;
import com.rowad.reporting.ReportArtifactStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OperationalSignalsTests {
    private static final Instant NOW = Instant.parse("2026-10-08T15:00:00Z");
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DocumentPdfRenderer renderer = mock(DocumentPdfRenderer.class);
    private final ReportArtifactStore exports = mock(ReportArtifactStore.class);
    private final OperationalSignals service = new OperationalSignals(jdbc, renderer, exports,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private void responses(boolean failDocuments, boolean failAll) throws Exception {
        when(jdbc.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class))).thenAnswer(call -> {
            var connection = mock(Connection.class);
            var statement = mock(PreparedStatement.class);
            var sql = new java.util.concurrent.atomic.AtomicReference<String>();
            when(connection.prepareStatement(anyString())).thenAnswer(prepare -> {
                sql.set(prepare.getArgument(0)); return statement;
            });
            ((PreparedStatementCreator) call.getArgument(0)).createPreparedStatement(connection);
            verify(statement).setQueryTimeout(3);
            if (failAll || (failDocuments && sql.get().contains("FROM document_job"))) {
                throw new DataAccessResourceFailureException("password=NEVER_EXPOSE customer=PRIVATE");
            }
            var row = mock(ResultSet.class);
            when(row.next()).thenReturn(true);
            when(row.getLong(anyString())).thenReturn(0L);
            when(row.getTimestamp("oldest")).thenReturn(Timestamp.from(NOW.minusSeconds(700)));
            if (sql.get().contains("FROM document_job")) {
                when(row.getLong("failed")).thenReturn(2L);
                when(row.getLong("expired")).thenReturn(1L);
                when(row.getLong("overdue")).thenReturn(3L);
            } else if (sql.get().contains("FROM login_throttle")) {
                assertTrue(sql.get().contains("WHERE scope='IP'"));
                when(row.getLong("failures")).thenReturn(7L);
                when(row.getLong("blocked_user")).thenReturn(1L);
            } else assertTrue(sql.get().contains("FROM report_job"));
            return ((ResultSetExtractor<?>) call.getArgument(1)).extractData(row);
        });
    }

    @Test void aggregatesIndependentDurableSignalsAndSetsPerStatementTimeout() throws Exception {
        responses(false, false);
        when(renderer.isConfigured()).thenReturn(true);
        when(exports.isConfigured()).thenReturn(true);
        var state = service.read();
        assertEquals("CONFIGURED", state.rendererConfiguration());
        assertEquals("CURRENT", state.documents().availability());
        assertEquals(2L, state.documents().failed());
        assertEquals(1L, state.documents().expiredLeases());
        assertEquals(3L, state.documents().overdueDueWork());
        assertEquals(NOW.minusSeconds(700), state.documents().oldestActiveAtUtc());
        assertEquals(0L, state.exports().failed());
        assertEquals(7L, state.logins().failuresInActiveIpWindows());
        assertEquals(1L, state.logins().blockedUsernameWindows());
        assertEquals(900, state.logins().windowSeconds());
        verify(jdbc, times(3)).query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class));
    }

    @Test void oneFailedProbeDoesNotMaskOtherSignalsOrInventZeroFailures() throws Exception {
        responses(true, false);
        var state = service.read();
        assertEquals("UNAVAILABLE", state.documents().availability());
        assertNull(state.documents().failed());
        assertNull(state.documents().measuredAtUtc());
        assertEquals("CURRENT", state.exports().availability());
        assertEquals("CURRENT", state.logins().availability());
    }

    @Test void databaseOutageProducesUnknownCountsWithoutRawExceptionsOrIdentities() throws Exception {
        responses(false, true);
        var state = service.read();
        assertEquals("UNAVAILABLE", state.exports().availability());
        assertNull(state.logins().failuresInActiveIpWindows());
        String json = JsonMapper.builder().build().writeValueAsString(state);
        for (String privateValue : new String[]{"password", "NEVER_EXPOSE", "PRIVATE", "subject_hash", "worker_id"})
            assertFalse(json.contains(privateValue));
        assertEquals("NOT_CONFIGURED", state.rendererConfiguration());
    }

    @Test void rendererProbeFailureIsExplicitAndConfigurationNeverClaimsRenderedSuccess() throws Exception {
        responses(false, false);
        when(renderer.isConfigured()).thenThrow(new SecurityException("private helper path"));
        assertEquals("UNAVAILABLE", service.read().rendererConfiguration());
    }
}
