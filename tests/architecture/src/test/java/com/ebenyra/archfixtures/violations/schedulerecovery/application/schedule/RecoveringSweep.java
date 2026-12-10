package com.ebenyra.archfixtures.violations.schedulerecovery.application.schedule;

import com.ebenyra.archfixtures.violations.schedulerecovery.application.RecoveryEvidenceChannel;

/** A schedule that states recovery evidence: exactly what a schedule must never do. */
public final class RecoveringSweep {

    private final RecoveryEvidenceChannel channel;

    public RecoveringSweep(RecoveryEvidenceChannel channel) {
        this.channel = channel;
    }

    public void tick() {
        channel.state("a statement from a schedule");
    }
}
