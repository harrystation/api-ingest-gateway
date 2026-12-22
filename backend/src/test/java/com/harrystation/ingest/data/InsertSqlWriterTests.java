package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;

class InsertSqlWriterTests {

    @Test
    void batchUnknownCountsAreNotFabricated() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10)).thenReturn(10);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsBatchUpdates()).thenReturn(true);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[]{1, Statement.SUCCESS_NO_INFO});

        InsertWriteResult result = new InsertSqlWriter(config).write(
            connection,
            table(),
            List.of(column()),
            List.of(List.of("a"), List.of("b")));

        assertNull(result.affectedRows());
        assertEquals(Boolean.FALSE, result.affectedRowsReliable());
        verify(statement, times(2)).addBatch();
    }

    @Test
    void batchKnownCountsAreSummed() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10)).thenReturn(0);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsBatchUpdates()).thenReturn(true);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[]{2, 3});

        InsertWriteResult result = new InsertSqlWriter(config).write(
            connection,
            table(),
            List.of(column()),
            List.of(List.of("a"), List.of("b")));

        assertEquals(5L, result.affectedRows());
        assertEquals(Boolean.TRUE, result.affectedRowsReliable());
    }

    private static ResolvedTable table() {
        return new ResolvedTable(
            null,
            null,
            "T",
            "TABLE",
            "\"T\"",
            "\"",
            IdentifierMode.UPPER,
            List.of(column()));
    }

    private static ColumnMetadata column() {
        return new ColumnMetadata(
            "NAME",
            "VARCHAR",
            Types.VARCHAR,
            100,
            null,
            true,
            null,
            false,
            false,
            1);
    }
}
