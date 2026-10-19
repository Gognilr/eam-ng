package com.plant.eam.common.security;

/** Platform-wide admission gate shared by HTTP writes and scheduled jobs. */
public interface MaintenanceGate {

    /** Attempts to admit a new HTTP write; returns {@code null} while the gate is closed. */
    Admission tryAcquireWrite();

    /** Waits until maintenance is complete and admits a scheduled job. */
    Admission awaitScheduledAdmission() throws InterruptedException;

    /** Atomically stops admitting new work. */
    boolean beginDraining();

    /** Waits for previously admitted work to finish. */
    void awaitQuiescent() throws InterruptedException;

    /**
     * Marks a drained operation active; confirms an already active, quiescent gate idempotently.
     */
    void activate();

    /** Reopens admission after cancellation or verified completion. */
    void open();

    /** Returns true only when startup restored a known open state. */
    boolean isOpen();

    interface Admission extends AutoCloseable {
        @Override
        void close();
    }
}
