package com.harrystation.ingest.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
class ApiTokenRotationAtomicityTests {

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private ApiTokenAuthenticator authenticator;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @MockitoSpyBean
    private ApiTokenRepository tokenRepository;

    @AfterEach
    void resetSpy() {
        Mockito.reset(tokenRepository);
    }

    @Test
    void rotateInsertFailureLeavesOldTokenActiveAndUnrevoked() {
        long dataSourceId = createDataSource();
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "atomic-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity("CAT", "PUB", "T_ATOMIC")),
            List.of(DataOperation.INSERT),
            true,
            null));

        Mockito.doThrow(new DataAccessResourceFailureException("forced token insert failure"))
            .when(tokenRepository)
            .insert(ArgumentMatchers.any(ApiTokenRecord.class));
        assertThrows(
            DataAccessResourceFailureException.class,
            () -> tokenService.rotate(Long.parseLong(created.tokenInfo().id())));

        ApiTokenResponse afterFailure = tokenService.get(Long.parseLong(created.tokenInfo().id()));
        assertEquals(false, afterFailure.revoked());
        authenticator.authenticate(created.token());

        Mockito.reset(tokenRepository);
        ApiTokenSecretResponse rotated = tokenService.rotate(Long.parseLong(created.tokenInfo().id()));
        assertNotEquals(created.token(), rotated.token());
        assertThrows(ApiException.class, () -> authenticator.authenticate(created.token()));
        assertTrue(rotated.token().startsWith("igt_"));
        authenticator.authenticate(rotated.token());
        assertEquals(true, tokenService.get(Long.parseLong(created.tokenInfo().id())).revoked());
    }

    private long createDataSource() {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "atomic-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            "jdbc:h2:mem:atomic_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1",
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            5,
            0,
            5,
            3000,
            null,
            true,
            0,
            null,
            null));
    }
}
