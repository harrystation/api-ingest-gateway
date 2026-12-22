package com.harrystation.ingest.data;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.*;
import java.sql.*;
import org.junit.jupiter.api.Test;
class TableTransactionSupportTests {
    static DataSourceRecord source(WritePolicy policy) {
        return new DataSourceRecord(1L,"test","mysql",1L,"jdbc:mysql://test/test","test","",
            policy,5,0,5,3000,null,true,0,null,null);
    }
    static ResolvedTable table(String name) {
        return new ResolvedTable("test",null,name,"TABLE","`test`.`"+name+"`","`",IdentifierMode.EXACT,java.util.List.of());
    }
    @Test void mysqlNonTransactionalTableIsRejectedDespiteServerSupport() throws Exception {
        var connection = mock(Connection.class); var metadata = mock(DatabaseMetaData.class);
        var statement = mock(PreparedStatement.class); var result = mock(ResultSet.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.supportsTransactions()).thenReturn(true);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true,false); when(result.getString(1)).thenReturn("MyISAM");
        assertEquals("TRANSACTION_UNSUPPORTED",assertThrows(ApiException.class,
            () -> TableTransactionSupport.require(connection,source(WritePolicy.REQUIRE_TRANSACTION),table("scores"))).getCode());
        verify(statement).setString(1,"test"); verify(statement).setString(2,"scores");
    }
    @Test void mysqlInnoDBIsAccepted() throws Exception {
        var connection = mock(Connection.class); var metadata = mock(DatabaseMetaData.class);
        var statement = mock(PreparedStatement.class); var result = mock(ResultSet.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.supportsTransactions()).thenReturn(true);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true,false); when(result.getString(1)).thenReturn("InnoDB");
        assertDoesNotThrow(() -> TableTransactionSupport.require(connection,source(WritePolicy.REQUIRE_TRANSACTION),table("scores")));
    }
    @Test void explicitNonTransactionalPolicyDoesNotDemandCertifiedDialect() {
        var connection = mock(Connection.class);
        TableTransactionSupport.require(connection,source(WritePolicy.ALLOW_NON_TRANSACTIONAL),table("scores"));
        verifyNoInteractions(connection);
    }
}
