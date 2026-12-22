package com.harrystation.ingest.cleanup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.SystemConfigService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class RetentionCleanupServiceTests {

    private static final Instant START = Instant.parse("2026-12-22T02:30:00Z");

    @Test
    void budgetMarksPartialAndStopsInsteadOfChasingMoreRows() {
        CleanupRunRepository repository = mock(CleanupRunRepository.class);
        SystemConfigService config = config();
        Clock clock = clock();
        stubStarts(repository);
        when(repository.findExpiredIds(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.findExpiredIds(eq("data_call_log"), any(), anyInt()))
            .thenReturn(List.of(1L, 2L));
        when(repository.deleteByIds(eq("data_call_log"), anyList())).thenReturn(2);
        when(repository.findExpiredCleanupRunIds(any(), anyInt())).thenReturn(List.of());

        RetentionCleanupService service = new RetentionCleanupService(
            repository, config, clock, 1, Duration.ofMinutes(1), 365);
        List<CleanupRun> runs = service.runAll();

        assertEquals(4, runs.size());
        assertEquals("PARTIAL", runs.get(0).status());
        assertEquals(2L, runs.get(0).deletedRows());
        assertEquals("达到单次清理批次/时间预算", runs.get(0).safeErrorMessage());
        verify(repository).finish(
            eq(1L),
            any(),
            eq(2L),
            eq("PARTIAL"),
            eq("达到单次清理批次/时间预算"));
    }

    @Test
    void batchFailureRecordsPartialCountAndStopsTask() {
        CleanupRunRepository repository = mock(CleanupRunRepository.class);
        SystemConfigService config = config();
        Clock clock = clock();
        stubStarts(repository);
        when(repository.findExpiredIds(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.findExpiredIds(eq("data_call_log"), any(), anyInt()))
            .thenReturn(List.of(1L, 2L), List.of(3L, 4L));
        when(repository.deleteByIds(eq("data_call_log"), eq(List.of(1L, 2L)))).thenReturn(2);
        when(repository.deleteByIds(eq("data_call_log"), eq(List.of(3L, 4L))))
            .thenThrow(new RuntimeException("batch failed"));
        when(repository.findExpiredCleanupRunIds(any(), anyInt())).thenReturn(List.of());

        RetentionCleanupService service = new RetentionCleanupService(
            repository, config, clock, 2, Duration.ofMinutes(1), 365);
        List<CleanupRun> runs = service.runAll();

        assertEquals("FAILED", runs.get(0).status());
        assertEquals(2L, runs.get(0).deletedRows());
        assertEquals("清理任务执行失败: RuntimeException", runs.get(0).safeErrorMessage());
        assertEquals("SUCCESS", runs.get(1).status());
        verify(repository).finish(
            eq(1L),
            any(),
            eq(2L),
            eq("FAILED"),
            eq("清理任务执行失败: RuntimeException"));
    }

    @Test
    void overlappingRunIsRejectedWithoutSecondMutation() throws Exception {
        CleanupRunRepository repository = mock(CleanupRunRepository.class);
        SystemConfigService config = config();
        Clock clock = clock();
        stubStarts(repository);
        when(repository.findExpiredCleanupRunIds(any(), anyInt())).thenReturn(List.of());
        when(repository.findExpiredIds(anyString(), any(), anyInt())).thenReturn(List.of());
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(repository.findExpiredIds(eq("data_call_log"), any(), anyInt())).thenAnswer(invocation -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return List.of();
        });

        RetentionCleanupService service = new RetentionCleanupService(
            repository, config, clock, 10, Duration.ofMinutes(1), 365);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(service::runAll);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            ApiException conflict = assertThrows(ApiException.class, service::runAll);
            assertEquals("CLEANUP_RUNNING", conflict.getCode());
            release.countDown();
            assertEquals(4, first.get(5, TimeUnit.SECONDS).size());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void cutoffIsFixedAtRunStartAndCleanupHistoryUsesItsRetention() {
        CleanupRunRepository repository = mock(CleanupRunRepository.class);
        SystemConfigService config = config();
        Clock clock = clock();
        stubStarts(repository);
        when(repository.findExpiredIds(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.findExpiredCleanupRunIds(any(), anyInt())).thenReturn(List.of());

        RetentionCleanupService service = new RetentionCleanupService(
            repository, config, clock, 10, Duration.ofMinutes(1), 365);
        service.runAll();

        ArgumentCaptor<Instant> callCutoff = ArgumentCaptor.forClass(Instant.class);
        verify(repository, times(3))
            .findExpiredIds(anyString(), callCutoff.capture(), anyInt());
        for (Instant cutoff : callCutoff.getAllValues()) {
            assertTrue(cutoff.isBefore(START));
        }
        assertEquals(START.minus(30, ChronoUnit.DAYS), callCutoff.getAllValues().get(0));
        assertEquals(START.minus(30, ChronoUnit.DAYS), callCutoff.getAllValues().get(1));
        assertEquals(START.minus(90, ChronoUnit.DAYS), callCutoff.getAllValues().get(2));

        ArgumentCaptor<Instant> historyCutoff = ArgumentCaptor.forClass(Instant.class);
        verify(repository).findExpiredCleanupRunIds(historyCutoff.capture(), anyInt());
        assertEquals(START.minus(365, ChronoUnit.DAYS), historyCutoff.getValue());
    }

    @Test
    void repositoryRejectsArbitraryTableNames() {
        CleanupRunRepository repository = new CleanupRunRepository(mock(JdbcTemplate.class));
        assertThrows(
            IllegalArgumentException.class,
            () -> repository.findExpiredIds("customer_business_table", START, 10));
        assertEquals(0, repository.deleteByIds("customer_business_table", List.of(1L)));
    }

    private static void stubStarts(CleanupRunRepository repository) {
        when(repository.start(anyString(), any())).thenReturn(1L, 2L, 3L, 4L);
    }

    private static Clock clock() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(START);
        when(clock.millis()).thenReturn(START.toEpochMilli());
        return clock;
    }

    private static SystemConfigService config() {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getInt(eq("cleanup.batch-size"), anyInt())).thenReturn(1000);
        when(config.getInt(eq("log.call.retention-days"), anyInt())).thenReturn(30);
        when(config.getInt(eq("log.audit.retention-days"), anyInt())).thenReturn(90);
        return config;
    }
}
