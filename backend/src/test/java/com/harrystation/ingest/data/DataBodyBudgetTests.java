package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import org.junit.jupiter.api.Test;

class DataBodyBudgetTests {

    @Test
    void transferMovesOwnershipAtomicallyAndReleaseIsIdempotent() {
        DataBodyBudget budget = budget(8, 8);
        DataBodyReservation reservation = budget.beginIntake();
        reservation.addIntake(4);
        assertEquals(4, budget.intakeBytes());
        assertEquals(0, budget.retainedBytes());

        assertTrue(reservation.transferToRetained());
        assertEquals(0, budget.intakeBytes());
        assertEquals(4, budget.retainedBytes());

        reservation.release();
        reservation.release();
        assertEquals(0, budget.intakeBytes());
        assertEquals(0, budget.retainedBytes());
        assertTrue(reservation.isReleased());
    }

    @Test
    void transferFailureLeavesIntakeChargedUntilCallerReleases() {
        DataBodyBudget budget = budget(8, 4);
        DataBodyReservation retained = budget.beginIntake();
        retained.addIntake(4);
        assertTrue(retained.transferToRetained());
        DataBodyReservation blocked = budget.beginIntake();
        blocked.addIntake(4);

        assertFalse(blocked.transferToRetained());
        assertEquals(4, budget.intakeBytes());
        assertEquals(4, budget.retainedBytes());

        blocked.release();
        assertEquals(0, budget.intakeBytes());
        retained.release();
        assertEquals(0, budget.retainedBytes());
    }

    @Test
    void intakeMemoryLimitRejectsWithoutChargingExtraBytes() {
        DataBodyBudget budget = budget(4, 4);
        DataBodyReservation reservation = budget.beginIntake();
        reservation.addIntake(3);
        try {
            ApiException exception = assertThrows(
                ApiException.class,
                () -> reservation.addIntake(2));
            assertEquals("DATA_INTAKE_MEMORY_LIMIT", exception.getCode());
            assertEquals(429, exception.getStatus().value());
            assertEquals(3, budget.intakeBytes());
        } finally {
            reservation.release();
        }
        assertEquals(0, budget.intakeBytes());
    }

    private static DataBodyBudget budget(long intakeLimit, long retainedLimit) {
        DataSchedulingSettings settings = mock(DataSchedulingSettings.class);
        when(settings.retryAfterSeconds()).thenReturn(1);
        return new DataBodyBudget(settings, new DataPlaneMetrics(), intakeLimit, retainedLimit);
    }
}
