package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;

class SelectSqlExecutorTests {

    @Test
    void oversizedTextClosesResultStatementAndReader() throws Exception {
        ColumnMetadata column = new ColumnMetadata(
            "NAME",
            "VARCHAR",
            Types.VARCHAR,
            1000,
            null,
            true,
            null,
            false,
            false,
            1);
        ResolvedTable table = new ResolvedTable(
            null,
            null,
            "T",
            "TABLE",
            "\"T\"",
            "\"",
            IdentifierMode.UPPER,
            List.of(column));
        SelectPlan plan = new SelectPlan(List.of(column), WhereClause.empty(), 10);

        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        SystemConfigService config = mock(SystemConfigService.class);
        ResponseSizeGuard guard = mock(ResponseSizeGuard.class);
        TrackingReader reader = new TrackingReader("x".repeat(100_000));
        when(config.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10)).thenReturn(10);
        when(guard.maxSelectResponseBytes()).thenReturn(100);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getCharacterStream(1)).thenReturn(reader);

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new SelectSqlExecutor(config, guard).execute(connection, table, plan));

        assertEquals("RESPONSE_TOO_LARGE", exception.getCode());
        verify(result).close();
        verify(statement).close();
        assertTrue(reader.closed);
    }

    private static final class TrackingReader extends Reader {

        private final StringReader delegate;
        private boolean closed;

        private TrackingReader(String value) {
            this.delegate = new StringReader(value);
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            return delegate.read(buffer, offset, length);
        }

        @Override
        public void close() {
            closed = true;
            delegate.close();
        }
    }
}
