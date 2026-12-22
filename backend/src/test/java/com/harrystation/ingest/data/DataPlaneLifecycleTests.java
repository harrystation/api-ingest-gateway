package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.SmartLifecycle;

class DataPlaneLifecycleTests {

    @Test
    void lifecycleStopsBeforeWebServerGracefulShutdown() {
        DataPlaneLifecycle lifecycle = new DataPlaneLifecycle(
            mock(DataExecutionPool.class),
            mock(DataSourceRegistry.class),
            mock(JdbcDriverRegistry.class));
        assertTrue(lifecycle.isAutoStartup());
        assertFalse(lifecycle.isPauseable());
        assertEquals(SmartLifecycle.DEFAULT_PHASE - 512, lifecycle.getPhase());
        assertTrue(lifecycle.getPhase() > SmartLifecycle.DEFAULT_PHASE - 1024);
    }

    @Test
    void shutdownOrderIsDrainThenPoolsThenDriversThenSchedulerThreads() {
        DataExecutionPool executionPool = mock(DataExecutionPool.class);
        DataSourceRegistry dataSourceRegistry = mock(DataSourceRegistry.class);
        JdbcDriverRegistry driverRegistry = mock(JdbcDriverRegistry.class);

        new DataPlaneLifecycle(executionPool, dataSourceRegistry, driverRegistry).shutdown();

        InOrder order = inOrder(executionPool, dataSourceRegistry, driverRegistry);
        order.verify(executionPool).shutdownDataPlane();
        order.verify(dataSourceRegistry).closeAll();
        order.verify(driverRegistry).closeAll();
        order.verify(executionPool).closeExecutors();
    }
}
