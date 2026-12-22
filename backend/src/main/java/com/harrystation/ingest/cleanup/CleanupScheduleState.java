package com.harrystation.ingest.cleanup;

import org.springframework.stereotype.Component;

/** The schedule actually registered for the current process lifetime. */
@Component
public class CleanupScheduleState {

    private volatile String activeCron = "0 30 2 * * *";

    public String activeCron() {
        return activeCron;
    }

    void setActiveCron(String cron) {
        this.activeCron = cron;
    }
}
