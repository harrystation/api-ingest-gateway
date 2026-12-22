package com.harrystation.ingest.data;

/**
 * Single-owner byte reservation. The request thread adds bytes in the intake
 * stage; the scheduler atomically transfers the reservation to retained
 * accounting before it owns the task. Worker completion/cancellation releases
 * it exactly once.
 */
public final class DataBodyReservation {

    enum Stage {
        INTAKE,
        RETAINED,
        RELEASED
    }

    private final DataBodyBudget budget;
    private long bytes;
    private Stage stage = Stage.INTAKE;

    DataBodyReservation(DataBodyBudget budget) {
        this.budget = budget;
    }

    public synchronized void addIntake(long amount) {
        if (stage != Stage.INTAKE) {
            throw new IllegalStateException("reservation is no longer in intake");
        }
        if (amount < 0) {
            throw new IllegalArgumentException("byte count must not be negative");
        }
        budget.reserveIntake(this, amount);
        bytes += amount;
    }

    public synchronized boolean transferToRetained() {
        if (stage != Stage.INTAKE) {
            return false;
        }
        if (!budget.transferIntakeToRetained(this, bytes)) {
            return false;
        }
        stage = Stage.RETAINED;
        return true;
    }

    public synchronized void release() {
        if (stage == Stage.RELEASED) {
            return;
        }
        budget.release(stage, bytes);
        stage = Stage.RELEASED;
    }

    public synchronized long bytes() {
        return bytes;
    }

    synchronized boolean isReleased() {
        return stage == Stage.RELEASED;
    }
}
