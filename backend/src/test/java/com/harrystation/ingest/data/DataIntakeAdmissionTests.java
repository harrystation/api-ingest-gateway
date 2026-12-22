package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import org.junit.jupiter.api.Test;

class DataIntakeAdmissionTests {

    @Test
    void intakeConcurrencyRejectsImmediatelyAndReleasesOnClose() {
        DataSchedulingSettings settings = mock(DataSchedulingSettings.class);
        when(settings.intakeMaxConcurrent()).thenReturn(1);
        when(settings.retryAfterSeconds()).thenReturn(2);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataIntakeAdmission admission = new DataIntakeAdmission(settings, metrics);
        DataIntakeAdmission.Permit first = admission.acquire();
        try {
            assertEquals(1, admission.activeCount());
            ApiException exception = assertThrows(ApiException.class, admission::acquire);
            assertEquals("DATA_INTAKE_BUSY", exception.getCode());
            assertEquals(429, exception.getStatus().value());
            assertEquals(2, exception.getRetryAfterSeconds());
            assertEquals(1, metrics.intakeBusyRejections());
        } finally {
            first.close();
        }
        assertEquals(0, admission.activeCount());

        DataIntakeAdmission.Permit second = admission.acquire();
        second.close();
        assertEquals(0, admission.activeCount());
    }

    @Test
    void intakeConcurrencyLimitCanIncreaseDynamically() {
        DataSchedulingSettings settings = mock(DataSchedulingSettings.class);
        when(settings.intakeMaxConcurrent()).thenReturn(1);
        when(settings.retryAfterSeconds()).thenReturn(1);
        DataIntakeAdmission admission = new DataIntakeAdmission(settings, new DataPlaneMetrics());
        DataIntakeAdmission.Permit first = admission.acquire();
        try {
            when(settings.intakeMaxConcurrent()).thenReturn(2);
            DataIntakeAdmission.Permit second = admission.acquire();
            try {
                assertEquals(2, admission.activeCount());
            } finally {
                second.close();
            }
        } finally {
            first.close();
        }
        assertEquals(0, admission.activeCount());
    }
}
