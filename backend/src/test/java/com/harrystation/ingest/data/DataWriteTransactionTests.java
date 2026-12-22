package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.WritePolicy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class DataWriteTransactionTests {

    @Test
    void commitFailureIsReportedAsUncertainResult() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsTransactions()).thenReturn(true);
        when(connection.getAutoCommit()).thenReturn(true);
        org.mockito.Mockito.doThrow(new SQLException("connection lost", "08006"))
            .when(connection).commit();

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new DataWriteTransaction().execute(
                connection,
                dataSource(WritePolicy.REQUIRE_TRANSACTION),
                1,
                ignored -> "done"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatus());
        assertEquals("TARGET_RESULT_UNCERTAIN", exception.getCode());
        verify(connection, never()).rollback();
    }

    @Test
    void workFailureRollsBackAndMapsConstraintViolation() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsTransactions()).thenReturn(true);
        when(connection.getAutoCommit()).thenReturn(true);

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new DataWriteTransaction().execute(
                connection,
                dataSource(WritePolicy.REQUIRE_TRANSACTION),
                1,
                ignored -> {
                    throw new SQLException("duplicate", "23505");
                }));

        assertEquals(HttpStatus.CONFLICT, exception.getStatus());
        assertEquals("TARGET_CONSTRAINT_VIOLATION", exception.getCode());
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    @Test
    void nonTransactionalMultiRowInsertIsRejectedBeforeWriting() throws Exception {
        Connection connection = mock(Connection.class);

        ApiException exception = assertThrows(
            ApiException.class,
            () -> new DataWriteTransaction().execute(
                connection,
                dataSource(WritePolicy.ALLOW_NON_TRANSACTIONAL),
                2,
                ignored -> "done"));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, exception.getStatus());
        assertEquals("ATOMIC_BATCH_UNSUPPORTED", exception.getCode());
        verify(connection, never()).prepareStatement(org.mockito.ArgumentMatchers.anyString());
    }

    private static DataSourceRecord dataSource(WritePolicy policy) {
        return new DataSourceRecord(
            1L,
            "test",
            "h2",
            1L,
            "jdbc:h2:mem:test",
            "sa",
            "",
            policy,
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
