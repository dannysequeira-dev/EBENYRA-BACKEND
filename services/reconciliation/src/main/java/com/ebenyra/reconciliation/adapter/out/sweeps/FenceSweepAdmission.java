package com.ebenyra.reconciliation.adapter.out.sweeps;

import com.ebenyra.infrastructure.recoveryadmission.FenceLease;
import com.ebenyra.infrastructure.recoveryadmission.FenceMonitor;
import com.ebenyra.reconciliation.application.port.SweepAdmission;

/**
 * Open means a valid recovery lease of the phase {@code OPEN} or {@code LEGACY}. It reads the lease that the monitor
 * already holds and asks nothing of the control plane, the database or the owners.
 */
public final class FenceSweepAdmission implements SweepAdmission {

    private final FenceMonitor monitor;

    public FenceSweepAdmission(FenceMonitor monitor) {
        this.monitor = monitor;
    }

    @Override
    public boolean open() {
        return monitor.lease()
                .map(FenceLease::statement)
                .map(statement ->
                        statement.phase().equals("OPEN") || statement.phase().equals("LEGACY"))
                .orElse(false);
    }
}
