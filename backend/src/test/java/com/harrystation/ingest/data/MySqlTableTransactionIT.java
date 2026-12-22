package com.harrystation.ingest.data;
import static org.junit.jupiter.api.Assertions.*;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.WritePolicy;
import java.sql.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Opt-in only: creates and drops one random schema on the isolated test server. */
@EnabledIfEnvironmentVariable(named="MYSQL_TARGET_TEST", matches="true")
class MySqlTableTransactionIT {
    @Test void verifiesRealInnoDBAndMyISAMPolicies() throws Exception {
        String schema="gateway_tx_review_"+UUID.randomUUID().toString().replace("-", "");
        String url="jdbc:mysql://"+System.getenv("MYSQL_HOST")+":"+System.getenv("MYSQL_PORT")
            +"/?connectTimeout=5000&socketTimeout=10000";
        try(var connection=DriverManager.getConnection(url,System.getenv("MYSQL_USER"),System.getenv("MYSQL_PASSWORD"))) {
            try {
                try(var sql=connection.createStatement()) {
                    sql.execute("CREATE DATABASE `"+schema+"`");
                }
                connection.setCatalog(schema);
                try(var sql=connection.createStatement()) {
                    sql.execute("CREATE TABLE transactional_rows(id INT PRIMARY KEY) ENGINE=InnoDB");
                    sql.execute("CREATE TABLE nontransactional_rows(id INT PRIMARY KEY) ENGINE=MyISAM");
                }
                var resolver=new PhysicalTableResolver();
                var identity=new com.harrystation.ingest.token.TableIdentity(schema,null,"transactional_rows");
                var required=TableTransactionSupportTests.source(WritePolicy.REQUIRE_TRANSACTION);
                var table=resolver.resolveAuthorized(connection,required,java.util.List.of(identity),identity,"denied",false);
                TableTransactionSupport.require(connection,required,table);
                assertThrows(ApiException.class, () -> new DataWriteTransaction().execute(connection,required,2,c -> {
                    try(var sql=c.createStatement()) {
                        sql.executeUpdate("INSERT INTO transactional_rows VALUES(1)");
                        sql.executeUpdate("INSERT INTO transactional_rows VALUES(1)");
                    } return 2;
                }));
                try(var sql=connection.createStatement();var rows=sql.executeQuery("SELECT COUNT(*) FROM transactional_rows")) {
                    rows.next();assertEquals(0,rows.getInt(1));
                }
                var nonIdentity=new com.harrystation.ingest.token.TableIdentity(schema,null,"nontransactional_rows");
                var nonTable=resolver.resolveAuthorized(connection,required,java.util.List.of(nonIdentity),nonIdentity,"denied",false);
                assertEquals("TRANSACTION_UNSUPPORTED",assertThrows(ApiException.class,
                    () -> TableTransactionSupport.require(connection,required,nonTable)).getCode());
                var non=TableTransactionSupportTests.source(WritePolicy.ALLOW_NON_TRANSACTIONAL);
                TableTransactionSupport.require(connection,non,nonTable);
                var outcome=new DataWriteTransaction().execute(connection,non,1,c -> {
                    try(var sql=c.createStatement()) { return sql.executeUpdate("INSERT INTO nontransactional_rows VALUES(1)"); }
                });
                assertFalse(outcome.transactional());assertEquals(1,outcome.value());
                assertEquals("ATOMIC_BATCH_UNSUPPORTED",assertThrows(ApiException.class,
                    () -> new DataWriteTransaction().execute(connection,non,2,c -> {fail("must not write");return 2;})).getCode());
            } finally {
                connection.setAutoCommit(true);
                try(var sql=connection.createStatement()) {sql.execute("DROP DATABASE IF EXISTS `"+schema+"`");}
            }
        }
    }
}
