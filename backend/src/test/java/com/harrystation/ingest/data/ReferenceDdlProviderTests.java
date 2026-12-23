package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.sql.Connection;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTimeoutException;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ReferenceDdlProviderTests {

    @Test
    void nativeTimeoutIsPropagatedAndNeverMaskedAsFallback() throws Exception {
        SystemConfigService config = mock(SystemConfigService.class);
        ResponseSizeGuard guard = mock(ResponseSizeGuard.class);
        when(config.getInt(anyString(), anyInt())).thenReturn(10);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenThrow(new SQLTimeoutException("timeout"));
        ReferenceDdlProvider provider = new ReferenceDdlProvider(config, guard);

        ApiException failure = assertThrows(
            ApiException.class,
            () -> provider.describe(connection, dataSource(), table()));

        assertEquals(HttpStatus.GATEWAY_TIMEOUT, failure.getStatus());
        assertEquals("TARGET_TIMEOUT", failure.getCode());
    }

    @Test
    void explicitlyUnsupportedNativeDdlFallsBackToBoundedMetadataDdl() throws Exception {
        SystemConfigService config = mock(SystemConfigService.class);
        ResponseSizeGuard guard = mock(ResponseSizeGuard.class);
        when(config.getInt(anyString(), anyInt())).thenReturn(10);
        when(guard.maxSelectResponseBytes()).thenReturn(5_242_880);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenThrow(new SQLFeatureNotSupportedException("no native"));
        ReferenceDdlProvider provider = new ReferenceDdlProvider(config, guard);

        ReferenceDdlProvider.DdlResult result = provider.describe(
            connection,
            dataSource(),
            table());

        assertEquals("JDBC_METADATA", result.source());
        assertFalse(result.exact());
        assertTrue(result.ddl().contains("CREATE TABLE"));
    }

    private static ResolvedTable table() {
        ColumnMetadata id = new ColumnMetadata(
            "ID", "BIGINT", Types.BIGINT, 64, null, false, null, false, false, 1);
        return new ResolvedTable(
            "db",
            null,
            "t",
            "TABLE",
            "`db`.`t`",
            "`",
            IdentifierMode.EXACT,
            List.of(id));
    }

    private static DataSourceRecord dataSource() {
        return new DataSourceRecord(
            null,
            "mysql-ddl-test",
            "mysql",
            null,
            "jdbc:mysql://unused",
            "sa",
            "",
            null,
            5,
            0,
            5,
            3000,
            null,
            true,
            0,
            null,
            null);
    }
}
