package com.harrystation.ingest.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.grant.DataSourceGrantCreateRequest;
import com.harrystation.ingest.grant.DataSourceGrantResponse;
import com.harrystation.ingest.grant.DataSourceGrantRevokeRequest;
import com.harrystation.ingest.grant.DataSourceGrantService;
import com.harrystation.ingest.grant.DataSourceGrantUpdateRequest;
import com.harrystation.ingest.grant.GrantTableValidator;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
class UserTokenConcurrencyTests {

    private static final long ADMIN_ACTOR_ID = 1L;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private UserService userService;

    @Autowired
    private DataSourceGrantService grantService;

    @Autowired
    private UserTokenService tokenService;

    @Autowired
    private ApiTokenService adminTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private GrantTableValidator grantTableValidator;

    @MockitoSpyBean
    private ApiTokenRepository tokenRepository;

    @BeforeEach
    void resetSpies() {
        Mockito.reset(grantTableValidator, tokenRepository);
    }

    @Test
    void userTokenCreateRacingGrantEditCannotUseStaleGrant() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (Boolean.FALSE.equals(invocation.getArgument(3))) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(grantTableValidator).resolveAuthorizedAndNormalize(
            any(), anyList(), anyList(), anyBoolean());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<ApiTokenSecretResponse> create = executor.submit(() -> tokenService.createForUser(
                fixture.user().id(),
                new UserTokenCreateRequest(
                    "race-create", fixture.dataSourceId(), List.of(table()), List.of(DataOperation.INSERT),
                    false, true, null)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            grantService.update(fixture.grantId(), new DataSourceGrantUpdateRequest(
                List.of(table()), List.of(DataOperation.INSERT), false, 0L));
            release.countDown();
            ExecutionException failure = assertThrows(
                ExecutionException.class, () -> create.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof ApiException);
            assertEquals("TOKEN_CONFIG_CHANGED", ((ApiException) failure.getCause()).getCode());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(0, activeUserTokens(fixture.user().id()));
        assertEquals(1, grantVersion(fixture.grantId()));
    }

    @Test
    void userTokenCreateRacingGrantRevokeCannotCreateStaleToken() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (Boolean.FALSE.equals(invocation.getArgument(3))) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(grantTableValidator).resolveAuthorizedAndNormalize(
            any(), anyList(), anyList(), anyBoolean());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<ApiTokenSecretResponse> create = executor.submit(() -> tokenService.createForUser(
                fixture.user().id(),
                new UserTokenCreateRequest(
                    "race-revoke", fixture.dataSourceId(), List.of(table()), List.of(DataOperation.INSERT),
                    false, true, null)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            grantService.revoke(fixture.grantId(), new DataSourceGrantRevokeRequest(0L));
            release.countDown();
            ExecutionException failure = assertThrows(
                ExecutionException.class, () -> create.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof ApiException);
            assertEquals("TOKEN_CONFIG_CHANGED", ((ApiException) failure.getCause()).getCode());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(0, activeUserTokens(fixture.user().id()));
        assertEquals(0, count(
            "SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            fixture.user().id(), fixture.dataSourceId()));
    }

    @Test
    void userTokenCreateRacingDataSourceCapabilityShrinkCannotUseStaleCeiling() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (Boolean.FALSE.equals(invocation.getArgument(3))) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(grantTableValidator).resolveAuthorizedAndNormalize(
            any(), anyList(), anyList(), anyBoolean());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<ApiTokenSecretResponse> create = executor.submit(() -> tokenService.createForUser(
                fixture.user().id(),
                new UserTokenCreateRequest(
                    "race-ds-capability", fixture.dataSourceId(), List.of(table()),
                    List.of(DataOperation.INSERT), true, true, null)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            dataSourceService.update(fixture.dataSourceId(), new DataSourceRequest(
                null, null, null, null, null, null, 0L, null, null, null, null, null,
                null, null, List.of(DataOperation.INSERT), false));
            release.countDown();
            ExecutionException failure = assertThrows(
                ExecutionException.class, () -> create.get(5, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof ApiException);
            assertEquals("TOKEN_CONFIG_CHANGED", ((ApiException) failure.getCause()).getCode());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(0, activeUserTokens(fixture.user().id()));
        assertEquals(1, count("SELECT version FROM data_source WHERE id = ?", fixture.dataSourceId()));
    }

    @Test
    void userTokenRotateRacingGrantEditEndsWithNoActiveToken() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse created = createToken(fixture, "race-rotate");
        long oldTokenId = Long.parseLong(created.tokenInfo().id());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (Boolean.TRUE.equals(invocation.getArgument(3))) {
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(grantTableValidator).resolveAuthorizedAndNormalize(
            any(), anyList(), anyList(), anyBoolean());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> grantUpdate = executor.submit(() -> grantService.update(
                fixture.grantId(), new DataSourceGrantUpdateRequest(
                    List.of(table()), List.of(DataOperation.INSERT), false, 0L)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            ApiTokenSecretResponse rotated = tokenService.rotateForUser(fixture.user().id(), oldTokenId);
            long newTokenId = Long.parseLong(rotated.tokenInfo().id());
            release.countDown();
            grantUpdate.get(5, TimeUnit.SECONDS);
            assertEquals(1, count(
                "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", newTokenId));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(0, activeUserTokens(fixture.user().id()));
    }

    @Test
    void userTokenRotateRacingUserDisableEndsRevoked() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse created = createToken(fixture, "race-disable");
        long tokenId = Long.parseLong(created.tokenInfo().id());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(tokenRepository).revokeUserTokensByOwner(fixture.user().id());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> disable = executor.submit(() -> userService.update(
                fixture.user().id(), "USER", false, ADMIN_ACTOR_ID));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<ApiTokenSecretResponse> rotate = executor.submit(
                () -> tokenService.rotateForUser(fixture.user().id(), tokenId));
            Thread.sleep(200);
            release.countDown();
            disable.get(5, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> rotate.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(1, count(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", tokenId));
        assertEquals(0, activeUserTokens(fixture.user().id()));
    }

    @Test
    void grantRevokeRacingRotateEndsRevoked() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse created = createToken(fixture, "race-grant-revoke");
        long tokenId = Long.parseLong(created.tokenInfo().id());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(tokenRepository).revokeUserTokensByGrant(fixture.grantId());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> revoke = executor.submit(() -> grantService.revoke(
                fixture.grantId(), new DataSourceGrantRevokeRequest(0L)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<ApiTokenSecretResponse> rotate = executor.submit(
                () -> tokenService.rotateForUser(fixture.user().id(), tokenId));
            Thread.sleep(200);
            release.countDown();
            revoke.get(5, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> rotate.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(1, count(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", tokenId));
        assertEquals(0, activeUserTokens(fixture.user().id()));
    }

    @Test
    void adminAndOwnerUpdatingSameTokenPreserveOwnership() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse created = createToken(fixture, "race-admin-user");
        long tokenId = Long.parseLong(created.tokenInfo().id());
        CyclicBarrier barrier = new CyclicBarrier(2);
        doAnswer(invocation -> {
            if (Boolean.FALSE.equals(invocation.getArgument(3))) {
                barrier.await(10, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(grantTableValidator).resolveAuthorizedAndNormalize(
            any(), anyList(), anyList(), anyBoolean());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<ApiTokenResponse> admin = executor.submit(() -> adminTokenService.update(
                tokenId, new ApiTokenRequest(
                    "admin-race", fixture.dataSourceId(), "json", List.of(table()),
                    List.of(DataOperation.INSERT, DataOperation.SELECT), true, null, false)));
            Future<ApiTokenResponse> owner = executor.submit(() -> tokenService.updateForUser(
                fixture.user().id(), tokenId, new UserTokenUpdateRequest(
                    "user-race", List.of(table()), List.of(DataOperation.INSERT, DataOperation.SELECT),
                    false, true, null)));
            int successes=0, conflicts=0;
            for(var pending : List.of(admin, owner)) {
                try {
                    var result=pending.get(10,TimeUnit.SECONDS);
                    successes++;
                    assertEquals("USER",result.ownerType());
                    assertEquals(Long.toString(fixture.user().id()),result.ownerUserId());
                } catch(ExecutionException failure) {
                    assertTrue(failure.getCause() instanceof ApiException);
                    assertEquals("TOKEN_CONFIG_CHANGED",((ApiException)failure.getCause()).getCode());
                    conflicts++;
                }
            }
            assertEquals(1,successes);assertEquals(1,conflicts);
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, count(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND owner_type = 'USER' AND owner_user_id = ?",
            tokenId, fixture.user().id()));
    }

    @Test
    void softDeleteRacingRevokeOnSameTokenIsSafe() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse created = createToken(fixture, "race-soft-delete");
        long tokenId = Long.parseLong(created.tokenInfo().id());
        tokenService.revokeForUser(fixture.user().id(), tokenId);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(tokenRepository).archive(tokenId);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> archive = executor.submit(
                () -> tokenService.archiveForUser(fixture.user().id(), List.of(tokenId)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<?> revoke = executor.submit(
                () -> tokenService.revokeForUser(fixture.user().id(), tokenId));
            Thread.sleep(200);
            release.countDown();
            archive.get(5, TimeUnit.SECONDS);
            try {
                revoke.get(5, TimeUnit.SECONDS);
            } catch (ExecutionException expected) {
                // If the soft delete commits first, the idempotent revoke sees
                // the archived token as 404. Either ordering must end archived.
            }
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
        assertEquals(1, count(
            "SELECT COUNT(*) FROM api_token_archive WHERE token_id = ?", tokenId));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", tokenId));
    }

    @Test
    void softDeleteAndRotateOfDifferentTokensRemainIndependent() throws Exception {
        Fixture fixture = fixture();
        ApiTokenSecretResponse first = createToken(fixture, "race-delete-one");
        ApiTokenSecretResponse second = createToken(fixture, "race-rotate-two");
        long firstId = Long.parseLong(first.tokenInfo().id());
        long secondId = Long.parseLong(second.tokenInfo().id());
        tokenService.revokeForUser(fixture.user().id(), firstId);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> archive = executor.submit(
                () -> tokenService.archiveForUser(fixture.user().id(), List.of(firstId)));
            Future<ApiTokenSecretResponse> rotate = executor.submit(
                () -> tokenService.rotateForUser(fixture.user().id(), secondId));
            archive.get(5, TimeUnit.SECONDS);
            ApiTokenSecretResponse rotated = rotate.get(5, TimeUnit.SECONDS);
            assertEquals(1, count(
                "SELECT COUNT(*) FROM api_token_archive WHERE token_id = ?", firstId));
            assertEquals(1, count(
                "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", secondId));
            assertEquals(1, count(
                "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NULL",
                Long.parseLong(rotated.tokenInfo().id())));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void largeIdsAreComparedByValue() {
        Fixture f=fixture();long u=1001001,g=2001001;
        jdbcTemplate.update("INSERT INTO sys_user(id,username,password_hash,role,enabled,must_change_password) VALUES (?,?,?,'USER',TRUE,FALSE)",u,"large-"+UUID.randomUUID(),"unused");
        jdbcTemplate.update("INSERT INTO data_source_grant(id,user_id,data_source_id,allowed_tables_json,allowed_operations_json,allow_table_info,version) SELECT ?,?,data_source_id,allowed_tables_json,allowed_operations_json,allow_table_info,version FROM data_source_grant WHERE id=?",g,u,f.grantId());
        jdbcTemplate.update("INSERT INTO data_source_grant_current(user_id,data_source_id,grant_id) VALUES (?,?,?)",u,f.dataSourceId(),g);
        var token=tokenService.createForUser(u,new UserTokenCreateRequest("large",f.dataSourceId(),List.of(table()),List.of(DataOperation.INSERT),false,true,null));
        assertEquals(List.of(DataOperation.INSERT),token.tokenInfo().effectiveAllowedOperations());
        long id=Long.parseLong(token.tokenInfo().id());
        tokenService.updateForUser(u,id,new UserTokenUpdateRequest("updated",null,null,null,null,null));
        assertEquals(List.of(DataOperation.INSERT),tokenService.rotateForUser(u,id).tokenInfo().effectiveAllowedOperations());
    }

    @Test void configurationChangeBeforeTokenLockRejectsStaleWrites() throws Exception {
        for(int scenario=0;scenario<3;scenario++) {
            final int mode=scenario;Fixture f=fixture();long id=Long.parseLong(createToken(f,"snapshot").tokenInfo().id());
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var first=new java.util.concurrent.atomic.AtomicBoolean(true);
            org.mockito.stubbing.Answer<Object> pause=inv->{if(first.compareAndSet(true,false)){entered.countDown();assertTrue(release.await(10,TimeUnit.SECONDS));}return inv.callRealMethod();};
            if(mode==2)doAnswer(pause).when(tokenRepository).findByIdForUpdate(id);
            else doAnswer(pause).when(tokenRepository).findByIdForUpdateForUser(f.user().id(),id);
            var executor=Executors.newSingleThreadExecutor();
            try {
                var pending=executor.submit(()->{if(mode==2)return tokenService.rotateAsAdmin(id);if(mode==1)return tokenService.rotateForUser(f.user().id(),id);return tokenService.updateForUser(f.user().id(),id,new UserTokenUpdateRequest("stale",null,null,null,null,null));});
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                jdbcTemplate.update("UPDATE api_token SET enabled=FALSE, expires_at=?, allowed_operations_json='[\"SELECT\"]' WHERE id=?",java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(600)),id);
                release.countDown();var failure=assertThrows(ExecutionException.class,()->pending.get(10,TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof ApiException);assertEquals("TOKEN_CONFIG_CHANGED",((ApiException)failure.getCause()).getCode());
                assertEquals(1,count("SELECT COUNT(*) FROM api_token WHERE id=? AND enabled=FALSE AND revoked_at IS NULL",id));assertEquals(1,activeUserTokens(f.user().id()));
            }finally{release.countDown();executor.shutdownNow();Mockito.reset(tokenRepository);}
        }
    }
    private ApiTokenSecretResponse createToken(Fixture fixture, String name) {
        return tokenService.createForUser(fixture.user().id(), new UserTokenCreateRequest(
            name, fixture.dataSourceId(), List.of(table()), List.of(DataOperation.INSERT),
            false, true, null));
    }

    private Fixture fixture() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String url = "jdbc:h2:mem:user_token_race_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_A");
            statement.execute("CREATE TABLE GRANT_A.ITEM (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "user-token-race-ds-" + suffix,
            driverRepository.findByCode("h2").orElseThrow().id(),
            url,
            "sa",
            "",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true));
        UserRecord user = userService.create("user-token-race-" + suffix, "Password123!", "USER", true);
        DataSourceGrantResponse grant = grantService.create(user.id(), new DataSourceGrantCreateRequest(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true));
        return new Fixture(user, dataSource, Long.parseLong(grant.id()));
    }

    private int activeUserTokens(long userId) {
        return count(
            "SELECT COUNT(*) FROM api_token WHERE owner_type = 'USER' AND owner_user_id = ? "
                + "AND revoked_at IS NULL AND id NOT IN (SELECT token_id FROM api_token_archive)",
            userId);
    }

    private int grantVersion(long grantId) {
        return count("SELECT version FROM data_source_grant WHERE id = ?", grantId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static TableIdentity table() {
        return new TableIdentity(null, "GRANT_A", "ITEM");
    }

    private record Fixture(UserRecord user, DataSourceResponse dataSource, long grantId) {
        long dataSourceId() {
            return Long.parseLong(dataSource.id());
        }
    }
}
