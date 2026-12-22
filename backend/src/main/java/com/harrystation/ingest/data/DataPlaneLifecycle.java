package com.harrystation.ingest.data;

import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Component;

/**
 * Explicit shutdown owner for the data plane.
 *
 * <p>It is a high-phase SmartLifecycle, so its stop runs before Spring Boot's
 * web-server graceful shutdown lifecycle (which uses MAX-1024). During the
 * drain the web server is still accepting connections and data controllers
 * answer SERVICE_DRAINING; queued DeferredResults are completed rather than
 * left hanging. The sequence is deterministic: stop admission and drain while
 * target pools still exist, then close target pools, then driver classloaders,
 * then the scheduler worker/timer/cancel threads. The @PreDestroy methods on
 * the dependencies are idempotent fallbacks.</p>
 */
@Component
@DependsOn({"dataExecutionPool", "dataSourceRegistry", "jdbcDriverRegistry"})
public class DataPlaneLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DataPlaneLifecycle.class);
    private static final int PHASE = SmartLifecycle.DEFAULT_PHASE - 512;

    private final DataExecutionPool executionPool;
    private final DataSourceRegistry dataSourceRegistry;
    private final JdbcDriverRegistry driverRegistry;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();

    public DataPlaneLifecycle(
        DataExecutionPool executionPool,
        DataSourceRegistry dataSourceRegistry,
        JdbcDriverRegistry driverRegistry
    ) {
        this.executionPool = executionPool;
        this.dataSourceRegistry = dataSourceRegistry;
        this.driverRegistry = driverRegistry;
    }

    @Override
    public void start() {
        running.set(true);
    }

    @Override
    public void stop() {
        shutdown();
        running.set(false);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return PHASE;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public boolean isPauseable() {
        // The data plane must not be torn down by a context-cache pause. Its
        // resources are released only by the final StopMode.ALL shutdown.
        return false;
    }

    @PreDestroy
    public void shutdown() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        log.info("Data plane shutdown sequence started");
        try {
            executionPool.shutdownDataPlane();
        } catch (RuntimeException ex) {
            log.error("Data plane drain failed; continuing teardown", ex);
        }
        try {
            dataSourceRegistry.closeAll();
        } catch (RuntimeException ex) {
            log.error("Target pool close failed", ex);
        }
        try {
            driverRegistry.closeAll();
        } catch (RuntimeException ex) {
            log.error("Driver classloader close failed", ex);
        } finally {
            executionPool.closeExecutors();
        }
        log.info("Data plane shutdown sequence finished");
    }
}
