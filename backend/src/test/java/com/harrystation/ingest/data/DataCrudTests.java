package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataCrudTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private JdbcTemplate metaJdbcTemplate;

    @Autowired
    private SystemConfigService configService;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void selectReturnsConvertedRowsAndCallLog() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", "123.45", 9007199254740993L,
            true, LocalDate.of(2026, 12, 22), LocalDateTime.of(2026, 12, 22, 10, 20, 30));
        insertItem(setup.target, "B", null, "0.50", 5L, false, null, null);

        String body = """
            {
              "requestId": "crud-select-1",
              "operation": "SELECT",
              "table": "CRUD_ITEMS",
              "columns": ["CODE", "NAME", "AMOUNT", "BIG_VALUE", "ACTIVE", "CREATED_DATE", "CREATED_AT", "GENERATED_NAME"],
              "where": [{"column": "CODE", "op": "eq", "value": "A"}]
            }
            """;

        dispatch(startAsync(setup.token, body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.data.operation").value("SELECT"))
            .andExpect(jsonPath("$.data.table").value("CRUD_ITEMS"))
            .andExpect(jsonPath("$.data.returnedRows").value(1))
            .andExpect(jsonPath("$.data.truncated").value(false))
            .andExpect(jsonPath("$.data.rows.length()").value(1))
            .andExpect(jsonPath("$.data.rows[0].CODE").value("A"))
            .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"))
            .andExpect(jsonPath("$.data.rows[0].AMOUNT").value("123.45"))
            .andExpect(jsonPath("$.data.rows[0].BIG_VALUE").value("9007199254740993"))
            .andExpect(jsonPath("$.data.rows[0].ACTIVE").value(true))
            .andExpect(jsonPath("$.data.rows[0].CREATED_DATE").value("2026-12-22"))
            .andExpect(jsonPath("$.data.rows[0].CREATED_AT").value("2026-12-22T10:20:30"))
            .andExpect(jsonPath("$.data.rows[0].GENERATED_NAME").value("ALPHA"));

        Integer returned = metaJdbcTemplate.queryForObject(
            "SELECT returned_rows FROM data_call_log WHERE request_id = ? AND operation = 'SELECT' AND status = 'SUCCESS'",
            Integer.class,
            "crud-select-1");
        assertEquals(1, returned);
    }

    @Test
    void explicitNullInsertAndUpdateAreSupported() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);

        dispatch(startAsync(setup.token, """
            {"operation":"INSERT","table":"CRUD_ITEMS",
             "rows":[{"CODE":"N","NAME":null,"ACTIVE":true}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(1));
        assertNull(itemName(setup.target, "N"));

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":null},
             "where":[{"column":"CODE","op":"eq","value":"N"}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(1));
        assertNull(itemName(setup.target, "N"));
    }

    @Test
    void selectSupportsWhereOperatorsAndEmptyResult() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);
        insertItem(setup.target, "B", null, null, null, false, null, null);
        insertItem(setup.target, "C", "gamma", null, null, true, null, null);

        String in = """
            {"requestId":"crud-in","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"in","values":["A","C"]}]}
            """;
        dispatch(startAsync(setup.token, in))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(2))
            .andExpect(jsonPath("$.data.returnedRows").value(2));

        String and = """
            {"requestId":"crud-and","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"in","values":["A","B"]},
                      {"column":"ACTIVE","op":"eq","value":true}]}
            """;
        dispatch(startAsync(setup.token, and))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(1))
            .andExpect(jsonPath("$.data.rows[0].CODE").value("A"));

        String isNull = """
            {"requestId":"crud-null","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"NAME","op":"isNull"}]}
            """;
        dispatch(startAsync(setup.token, isNull))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(1))
            .andExpect(jsonPath("$.data.rows[0].CODE").value("B"));

        String isNotNull = """
            {"requestId":"crud-not-null","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"NAME","op":"isNotNull"}]}
            """;
        dispatch(startAsync(setup.token, isNotNull))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(2));

        String emptyWhere = """
            {"requestId":"crud-empty-where","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"where":[]}
            """;
        dispatch(startAsync(setup.token, emptyWhere))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(3));

        String empty = """
            {"requestId":"crud-empty","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":"missing"}]}
            """;
        dispatch(startAsync(setup.token, empty))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(0))
            .andExpect(jsonPath("$.data.returnedRows").value(0))
            .andExpect(jsonPath("$.data.truncated").value(false));
    }

    @Test
    void selectDefaultLimitAndTruncation() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertSimpleRows(setup.target, 101);

        String defaultLimit = """
            {"requestId":"crud-default-limit","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"]}
            """;
        dispatch(startAsync(setup.token, defaultLimit))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.returnedRows").value(100))
            .andExpect(jsonPath("$.data.rows.length()").value(100))
            .andExpect(jsonPath("$.data.truncated").value(true));

        String limitTwo = """
            {"requestId":"crud-limit-two","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"limit":2}
            """;
        dispatch(startAsync(setup.token, limitTwo))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.returnedRows").value(2))
            .andExpect(jsonPath("$.data.rows.length()").value(2))
            .andExpect(jsonPath("$.data.truncated").value(true));

        String exact = """
            {"requestId":"crud-limit-exact","operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"limit":101}
            """;
        dispatch(startAsync(setup.token, exact))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.returnedRows").value(101))
            .andExpect(jsonPath("$.data.truncated").value(false));
    }

    @Test
    void updateAndDeleteNormalAndZeroRows() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", "1.00", null, true, null, null);
        insertItem(setup.target, "B", "beta", "2.00", null, false, null, null);

        String update = """
            {"requestId":"crud-update-1","operation":"UPDATE","table":"CRUD_ITEMS",
             "values":{"NAME":"updated","AMOUNT":"222.22"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """;
        dispatch(startAsync(setup.token, update))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.operation").value("UPDATE"))
            .andExpect(jsonPath("$.data.affectedRows").value(1))
            .andExpect(jsonPath("$.data.affectedRowsReliable").value(true))
            .andExpect(jsonPath("$.data.transactional").value(true));
        assertEquals("updated", itemName(setup.target, "A"));
        assertEquals("beta", itemName(setup.target, "B"));
        assertEquals("222.22", itemAmount(setup.target, "A"));

        String zeroUpdate = """
            {"requestId":"crud-update-zero","operation":"UPDATE","table":"CRUD_ITEMS",
             "values":{"NAME":"nobody"},
             "where":[{"column":"CODE","op":"eq","value":"missing"}]}
            """;
        dispatch(startAsync(setup.token, zeroUpdate))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(0))
            .andExpect(jsonPath("$.data.transactional").value(true));

        String delete = """
            {"requestId":"crud-delete-1","operation":"DELETE","table":"CRUD_ITEMS",
             "where":[{"column":"CODE","op":"eq","value":"B"}]}
            """;
        dispatch(startAsync(setup.token, delete))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.operation").value("DELETE"))
            .andExpect(jsonPath("$.data.affectedRows").value(1))
            .andExpect(jsonPath("$.data.transactional").value(true));
        assertEquals(1, itemCount(setup.target));
        assertEquals("A", itemCodeById(setup.target, "A"));

        String zeroDelete = """
            {"requestId":"crud-delete-zero","operation":"DELETE","table":"CRUD_ITEMS",
             "where":[{"column":"CODE","op":"eq","value":"missing"}]}
            """;
        dispatch(startAsync(setup.token, zeroDelete))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(0));

        Integer updateLog = metaJdbcTemplate.queryForObject(
            "SELECT affected_rows FROM data_call_log WHERE request_id = ? AND operation = 'UPDATE' AND status = 'SUCCESS'",
            Integer.class,
            "crud-update-1");
        assertEquals(1, updateLog);
        Integer deleteLog = metaJdbcTemplate.queryForObject(
            "SELECT affected_rows FROM data_call_log WHERE request_id = ? AND operation = 'DELETE' AND status = 'SUCCESS'",
            Integer.class,
            "crud-delete-1");
        assertEquals(1, deleteLog);
    }

    @Test
    void updateDeleteRequireNonEmptyWhereAndTargetUnchanged() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", "1.00", null, true, null, null);

        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"changed"}}
            """, 400, "WHERE_REQUIRED");
        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"changed"},"where":[]}
            """, 400, "WHERE_REQUIRED");
        expectDataError(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS"}
            """, 400, "WHERE_REQUIRED");
        expectDataError(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS","where":[]}
            """, 400, "WHERE_REQUIRED");

        assertEquals(1, itemCount(setup.target));
        assertEquals("alpha", itemName(setup.target, "A"));
    }

    @Test
    void selectValidationRules() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);

        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["NOPE"]}
            """, 400, "UNKNOWN_COLUMN");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["*"]}
            """, 400, "UNKNOWN_COLUMN");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE","code"]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":[]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"limit":0}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"limit":1001}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"rows":[]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["BLOB_DATA"]}
            """, 422, "TYPE_UNSUPPORTED");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CLOB_DATA"]}
            """, 422, "TYPE_UNSUPPORTED");
    }

    @Test
    void updateAndDeleteValidationRules() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);

        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NOPE":"x"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """, 400, "UNKNOWN_COLUMN");
        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"ID":99},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("主键列不可修改: ID"));
        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"GENERATED_NAME":"X"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("生成列不可修改: GENERATED_NAME"));
        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"BIG_VALUE":"not-a-number"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"x"},"columns":["NAME"],
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS","values":{"NAME":"x"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """, 400, "VALIDATION_ERROR");
    }

    @Test
    void whereValidationRules() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);

        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],"where":"CODE = 'A'"}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":{"bad":true}}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":"A","extra":1}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"NOPE","op":"eq","value":"A"}]}
            """, 400, "UNKNOWN_COLUMN");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"BIG_VALUE","op":"eq","value":"not-a-number"}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":null}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"in","values":[]}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"in","values":["A",null]}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"NAME","op":"isNull","value":"x"}]}
            """, 400, "VALIDATION_ERROR");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"like","value":"A"}]}
            """, 400, "VALIDATION_ERROR");

        List<Map<String, Object>> manyConditions = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            manyConditions.add(Map.of("column", "CODE", "op", "eq", "value", "A"));
        }
        expectDataError(setup.token, selectRequest("crud-many-conditions", manyConditions),
            400, "VALIDATION_ERROR");

        List<String> tooManyIn = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooManyIn.add("v" + i);
        }
        expectDataError(setup.token, selectRequest("crud-many-in", List.of(
            Map.of("column", "CODE", "op", "in", "values", tooManyIn))),
            400, "VALIDATION_ERROR");

        List<Map<String, Object>> manyParameters = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            List<String> values = new ArrayList<>();
            for (int j = 0; j < 100; j++) {
                values.add("v" + i + "_" + j);
            }
            manyParameters.add(Map.of("column", "CODE", "op", "in", "values", values));
        }
        expectDataError(setup.token, selectRequest("crud-many-params", manyParameters),
            400, "VALIDATION_ERROR");
    }

    @Test
    void physicalAuthorizationAndSqlFragments() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);
        insertItem(setup.target, "B", "beta", null, null, false, null, null);

        expectDataError(setup.token, """
            {"operation":"SELECT","table":"SECRET_ITEMS","columns":["ID"]}
            """, 403, "FORBIDDEN");
        expectDataError(setup.token, """
            {"operation":"SELECT","catalog":"%s","schema":"OTHER","table":"CRUD_ITEMS","columns":["ID"]}
            """.formatted(setup.target.catalog()), 403, "FORBIDDEN");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS; DROP TABLE CRUD_ITEMS","columns":["CODE"]}
            """, 403, "FORBIDDEN");
        expectDataError(setup.token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["NAME); DROP TABLE CRUD_ITEMS; --"]}
            """, 400, "UNKNOWN_COLUMN");

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"x' OR 1=1 --"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(1));
        assertEquals("x' OR 1=1 --", itemName(setup.target, "A"));
        assertEquals("beta", itemName(setup.target, "B"));

        String injectFilter = """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":"A' OR '1'='1"}]}
            """;
        dispatch(startAsync(setup.token, injectFilter))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows.length()").value(0));
        assertEquals(2, itemCount(setup.target));
    }

    @Test
    void transactionConstraintFailuresRollBackAndDeleteForeignKeyFails() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);
        insertItem(setup.target, "B", "beta", null, null, false, null, null);

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"CODE":"SAME"},
             "where":[{"column":"CODE","op":"in","values":["A","B"]}]}
            """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TARGET_CONSTRAINT_VIOLATION"));
        assertEquals("A", itemCodeById(setup.target, "A"));
        assertEquals("B", itemCodeById(setup.target, "B"));

        insertChild(setup.target, "A");
        dispatch(startAsync(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS",
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TARGET_CONSTRAINT_VIOLATION"));
        assertEquals(2, itemCount(setup.target));
        assertEquals(1, childCount(setup.target));
    }

    @Test
    void lockWaitFailureMapsToTargetLockTimeout() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "C", "gamma", null, null, true, null, null);

        try (Connection lock = DriverManager.getConnection(setup.target.url(), "sa", "")) {
            lock.setAutoCommit(false);
            try (Statement statement = lock.createStatement()) {
                statement.executeUpdate("UPDATE CRUD_ITEMS SET NAME = 'locked' WHERE CODE = 'C'");
            }
            try {
                dispatch(startAsync(setup.token, """
                    {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"blocked"},
                     "where":[{"column":"CODE","op":"eq","value":"C"}]}
                    """))
                    .andExpect(status().isGatewayTimeout())
                    .andExpect(jsonPath("$.code").value("TARGET_LOCK_TIMEOUT"));
            } finally {
                lock.rollback();
            }
        }
        assertEquals("gamma", itemName(setup.target, "C"));
    }

    @Test
    void transactionalUpdateAndDeleteAllowMultipleAffectedRows() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);
        insertItem(setup.target, "B", "beta", null, null, true, null, null);
        insertItem(setup.target, "C", "gamma", null, null, false, null, null);

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"bulk"},
             "where":[{"column":"ACTIVE","op":"eq","value":true}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(2))
            .andExpect(jsonPath("$.data.transactional").value(true));

        dispatch(startAsync(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS",
             "where":[{"column":"ACTIVE","op":"eq","value":true}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(2))
            .andExpect(jsonPath("$.data.transactional").value(true));
        assertEquals(1, itemCount(setup.target));
        assertEquals("gamma", itemName(setup.target, "C"));
    }

    @Test
    void nonTransactionalUpdateAndDeleteAllowMultipleAffectedRows() throws Exception {
        Setup setup = setup(WritePolicy.ALLOW_NON_TRANSACTIONAL);
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);
        insertItem(setup.target, "B", "beta", null, null, true, null, null);
        insertItem(setup.target, "C", "gamma", null, null, false, null, null);

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_ITEMS","values":{"NAME":"bulk"},
             "where":[{"column":"ACTIVE","op":"eq","value":true}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(2))
            .andExpect(jsonPath("$.data.transactional").value(false))
            .andExpect(jsonPath("$.data.affectedRowsReliable").value(true));

        dispatch(startAsync(setup.token, """
            {"operation":"DELETE","table":"CRUD_ITEMS",
             "where":[{"column":"ACTIVE","op":"eq","value":true}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.affectedRows").value(2))
            .andExpect(jsonPath("$.data.transactional").value(false));
        assertEquals(1, itemCount(setup.target));
        assertEquals("gamma", itemName(setup.target, "C"));
    }

    @Test
    void viewSelectWorksButWritesRequireTransactionSupport() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION, "CRUD_VIEW");
        insertItem(setup.target, "A", "alpha", null, null, true, null, null);

        dispatch(startAsync(setup.token, """
            {"operation":"SELECT","table":"CRUD_VIEW","columns":["CODE","NAME"],
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows[0].CODE").value("A"))
            .andExpect(jsonPath("$.data.rows[0].NAME").value("alpha"));

        dispatch(startAsync(setup.token, """
            {"operation":"UPDATE","table":"CRUD_VIEW","values":{"NAME":"changed"},
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("TRANSACTION_UNSUPPORTED"));
        dispatch(startAsync(setup.token, """
            {"operation":"DELETE","table":"CRUD_VIEW",
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("TRANSACTION_UNSUPPORTED"));
        assertEquals("alpha", itemName(setup.target, "A"));
    }

    @Test
    void multipleNormalRowsAccumulateBeyondResponseBudget() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertSimpleRows(setup.target, 20);
        String original = configService.getString(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "5242880");
        try {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "300"),
                "test");
            dispatch(startAsync(setup.token, """
                {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE","NAME"],"limit":20}
                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, original),
                "test");
        }
    }

    @Test
    void oversizedSelectReleasesPooledConnectionForNextRequest() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(
            target, WritePolicy.REQUIRE_TRANSACTION, 1, 1000);
        String token = createToken(dataSourceId, "CRUD_ITEMS");
        insertItem(target, "A", "x".repeat(4000), null, null, true, null, null);
        String original = configService.getString(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "5242880");
        try {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "512"),
                "test");
            dispatch(startAsync(token, """
                {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE","NAME"],
                 "where":[{"column":"CODE","op":"eq","value":"A"}]}
                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, original),
                "test");
        }

        dispatch(startAsync(token, """
            {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
             "where":[{"column":"CODE","op":"eq","value":"A"}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.rows[0].CODE").value("A"));
    }

    @Test
    void responseSizeLimitReturnsCompleteError() throws Exception {
        Setup setup = setup(WritePolicy.REQUIRE_TRANSACTION);
        insertItem(setup.target, "A", "x".repeat(4000), null, null, true, null, null);
        String original = configService.getString(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "5242880");
        try {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "512"),
                "test");
            dispatch(startAsync(setup.token, """
                {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE","NAME"],
                 "where":[{"column":"CODE","op":"eq","value":"A"}]}
                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));

            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "64"),
                "test");
            dispatch(startAsync(setup.token, """
                {"operation":"SELECT","table":"CRUD_ITEMS","columns":["CODE"],
                 "where":[{"column":"CODE","op":"eq","value":"missing"}]}
                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, original),
                "test");
        }
    }

    private ResultActions dispatch(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    private MvcResult startAsync(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private void expectDataError(String token, String body, int status, String code) throws Exception {
        dispatch(startAsync(token, body))
            .andExpect(result -> assertEquals(
                status,
                result.getResponse().getStatus(),
                result.getResponse().getContentAsString()))
            .andExpect(jsonPath("$.code").value(code));
    }

    private String selectRequest(String requestId, List<Map<String, Object>> where) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("requestId", requestId);
        request.put("operation", "SELECT");
        request.put("table", "CRUD_ITEMS");
        request.put("columns", List.of("CODE"));
        request.put("where", where);
        return objectMapper.writeValueAsString(request);
    }

    private Setup setup(WritePolicy policy) throws Exception {
        return setup(policy, "CRUD_ITEMS");
    }

    private Setup setup(WritePolicy policy, String allowedTable) throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target, policy);
        String token = createToken(dataSourceId, allowedTable);
        return new Setup(target, dataSourceId, token);
    }

    private String createToken(long dataSourceId, String allowedTable) {
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "crud-test-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, allowedTable)),
            List.of(DataOperation.values()),
            true,
            null));
        return created.token();
    }

    private long createDataSource(Target target, WritePolicy policy) {
        return createDataSource(target, policy, 5, 3000);
    }

    private long createDataSource(
        Target target,
        WritePolicy policy,
        int poolMax,
        int connectionTimeoutMs
    ) {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "crud-test-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            target.url(),
            "sa",
            "",
            policy,
            poolMax,
            0,
            5,
            connectionTimeoutMs,
            null,
            true,
            0,
            null,
            null));
    }

    private Target newTarget() throws Exception {
        String name = "data_crud_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:" + name
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=100";
        String catalog;
        String schema;
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            catalog = connection.getCatalog();
            schema = connection.getSchema();
            statement.execute("""
                CREATE TABLE CRUD_ITEMS (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(4000),
                    AMOUNT DECIMAL(12, 2),
                    BIG_VALUE BIGINT,
                    ACTIVE BOOLEAN,
                    CREATED_DATE DATE,
                    CREATED_AT TIMESTAMP,
                    UPDATED_AT TIMESTAMP,
                    GENERATED_NAME VARCHAR(4000) GENERATED ALWAYS AS (UPPER(NAME)),
                    BLOB_DATA BLOB,
                    CLOB_DATA CLOB
                )
                """);
            statement.execute("""
                CREATE VIEW CRUD_VIEW AS
                SELECT CODE, NAME, AMOUNT, BIG_VALUE, ACTIVE, CREATED_DATE, CREATED_AT, GENERATED_NAME
                FROM CRUD_ITEMS
                """);
            statement.execute("""
                CREATE TABLE CRUD_CHILDREN (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    PARENT_ID BIGINT NOT NULL,
                    CONSTRAINT FK_CRUD_PARENT FOREIGN KEY (PARENT_ID) REFERENCES CRUD_ITEMS(ID)
                )
                """);
            statement.execute("CREATE TABLE SECRET_ITEMS (ID BIGINT PRIMARY KEY, CODE VARCHAR(32))");
            statement.execute("CREATE SCHEMA OTHER");
            statement.execute("CREATE TABLE OTHER.CRUD_ITEMS (ID BIGINT PRIMARY KEY, CODE VARCHAR(32))");
        }
        return new Target(url, catalog, schema);
    }

    private void insertItem(
        Target target,
        String code,
        String name,
        String amount,
        Long bigValue,
        Boolean active,
        LocalDate date,
        LocalDateTime timestamp
    ) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement statement = connection.prepareStatement("""
                 INSERT INTO CRUD_ITEMS
                     (CODE, NAME, AMOUNT, BIG_VALUE, ACTIVE, CREATED_DATE, CREATED_AT)
                 VALUES (?, ?, ?, ?, ?, ?, ?)
                 """)) {
            statement.setString(1, code);
            if (name == null) {
                statement.setNull(2, Types.VARCHAR);
            } else {
                statement.setString(2, name);
            }
            if (amount == null) {
                statement.setNull(3, Types.DECIMAL);
            } else {
                statement.setBigDecimal(3, new BigDecimal(amount));
            }
            if (bigValue == null) {
                statement.setNull(4, Types.BIGINT);
            } else {
                statement.setLong(4, bigValue);
            }
            if (active == null) {
                statement.setNull(5, Types.BOOLEAN);
            } else {
                statement.setBoolean(5, active);
            }
            if (date == null) {
                statement.setNull(6, Types.DATE);
            } else {
                statement.setDate(6, Date.valueOf(date));
            }
            if (timestamp == null) {
                statement.setNull(7, Types.TIMESTAMP);
            } else {
                statement.setTimestamp(7, Timestamp.valueOf(timestamp));
            }
            statement.executeUpdate();
        }
    }

    private void insertSimpleRows(Target target, int count) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement statement = connection.prepareStatement(
                 "INSERT INTO CRUD_ITEMS (CODE, NAME) VALUES (?, ?)")) {
            for (int i = 0; i < count; i++) {
                statement.setString(1, "R" + String.format("%03d", i));
                statement.setString(2, "row-" + i);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertChild(Target target, String parentCode) throws Exception {
        long parentId;
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement find = connection.prepareStatement(
                 "SELECT ID FROM CRUD_ITEMS WHERE CODE = ?")) {
            find.setString(1, parentCode);
            try (ResultSet result = find.executeQuery()) {
                result.next();
                parentId = result.getLong(1);
            }
            try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO CRUD_CHILDREN (PARENT_ID) VALUES (?)")) {
                insert.setLong(1, parentId);
                insert.executeUpdate();
            }
        }
    }

    private int itemCount(Target target) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM CRUD_ITEMS")) {
            result.next();
            return result.getInt(1);
        }
    }

    private int childCount(Target target) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM CRUD_CHILDREN")) {
            result.next();
            return result.getInt(1);
        }
    }

    private String itemName(Target target, String code) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT NAME FROM CRUD_ITEMS WHERE CODE = ?")) {
            statement.setString(1, code);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }

    private String itemAmount(Target target, String code) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT AMOUNT FROM CRUD_ITEMS WHERE CODE = ?")) {
            statement.setString(1, code);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getBigDecimal(1).toPlainString();
            }
        }
    }

    private String itemCodeById(Target target, String code) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT CODE FROM CRUD_ITEMS WHERE CODE = ?")) {
            statement.setString(1, code);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }

    private record Target(String url, String catalog, String schema) {
    }

    private record Setup(Target target, long dataSourceId, String token) {
    }
}
