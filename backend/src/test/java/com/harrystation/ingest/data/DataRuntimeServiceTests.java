package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
class DataRuntimeServiceTests {

    @Autowired
    private DataRuntimeService runtimeService;

    @Autowired
    private SystemConfigService configService;

    @Autowired
    private DataSchedulingSettings settings;

    @Autowired
    private DataBodyBudget bodyBudget;

    @MockitoSpyBean
    private DataExecutionPool executionPool;

    @Test
    void defaultSettingsMatchTheStepSixContract() {
        assertEquals(10, settings.globalMaxConcurrency());
        assertEquals(100, executionPool.queueCapacity());
        assertEquals(30, settings.queueTimeoutSeconds());
        assertEquals(15, settings.executionBudgetSeconds());
        assertEquals(1, settings.retryAfterSeconds());
        assertEquals(20, settings.intakeMaxConcurrent());
        assertEquals(5_242_880, configService.getInt(ConfigKeys.DATA_MAX_JSON_BYTES, 0));
        assertEquals(10, settings.statementTimeoutSeconds());
        assertEquals(50, settings.asyncTimeoutSeconds());
        assertEquals(30_000L, settings.shutdownDrainMillis());
        assertEquals(64L * 1024L * 1024L, bodyBudget.intakeLimitBytes());
        assertEquals(64L * 1024L * 1024L, bodyBudget.retainedLimitBytes());
    }

    @Test
    void dynamicGlobalConcurrencyAppliesImmediatelyAndCanBeRestored() {
        int original = configService.getInt(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, 10);
        try {
            runtimeService.update(
                Map.of(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, "2"),
                "test");
            assertEquals(2, settings.globalMaxConcurrency());
            assertEquals(2, executionPool.maxConcurrency());
            assertEquals(2, configService.getInt(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, 10));
        } finally {
            runtimeService.update(
                Map.of(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, Integer.toString(original)),
                "test");
        }
        assertEquals(original, settings.globalMaxConcurrency());
    }

    @Test
    void restartOnlyQueueCapacityPersistsButDoesNotResizeCurrentScheduler() {
        int originalCapacity = configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100);
        int currentSchedulerCapacity = executionPool.queueCapacity();
        int target = originalCapacity == 0 ? 1 : 0;
        try {
            runtimeService.update(
                Map.of(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(target)),
                "test");
            assertEquals(target, configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100));
            assertEquals(currentSchedulerCapacity, executionPool.queueCapacity());
            assertTrue(runtimeService.snapshot().toString().contains("restartRequired"));
        } finally {
            runtimeService.update(
                Map.of(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(originalCapacity)),
                "test");
        }
    }

    @Test
    void invalidCrossConfigurationIsRejectedWithoutPersistence() {
        int originalAsync = configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50);
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> runtimeService.update(
                    Map.of(
                        ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, "20",
                        ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30",
                        ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "15"),
                    "test"));
            assertEquals(400, exception.getStatus().value());
            assertEquals(originalAsync, configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, Integer.toString(originalAsync)),
                "test");
        }
    }

    @Test
    void memoryBudgetBelowMaximumBodyIsRejected() {
        ApiException exception = assertThrows(
            ApiException.class,
            () -> runtimeService.update(
                Map.of(
                    ConfigKeys.DATA_MAX_JSON_BYTES, "5242880",
                    ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB, "1",
                    ConfigKeys.DATA_INTAKE_MEMORY_MB, "1"),
                "test"));
        assertEquals(400, exception.getStatus().value());
    }

    @Test
    void executionConfigurationCannotBeChangedWhileDraining() {
        doReturn(true).when(executionPool).isDraining();
        String original = configService.getString(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, "10");
        ApiException exception = assertThrows(
            ApiException.class,
            () -> runtimeService.update(
                Map.of(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, "2"),
                "test"));
        assertEquals(503, exception.getStatus().value());
        assertEquals("SERVICE_DRAINING", exception.getCode());
        assertEquals(original, configService.getString(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, "10"));
    }

    @Test
    void snapshotExposesMetricsAndRestartRequiredMetadata() {
        Map<String, Object> snapshot = runtimeService.snapshot();
        assertTrue(snapshot.containsKey("configuration"));
        assertTrue(snapshot.containsKey("metrics"));
        assertTrue(snapshot.containsKey("connectionPools"));
        assertTrue(snapshot.containsKey("restartRequired"));
        assertEquals(false, snapshot.get("draining"));
        @SuppressWarnings("unchecked")
        Map<String, Boolean> restart = (Map<String, Boolean>) snapshot.get("restartRequired");
        assertEquals(Boolean.TRUE, restart.get(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY));
        assertEquals(Boolean.FALSE, restart.get(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY));
        assertFalse(restart.isEmpty());
    }
}
