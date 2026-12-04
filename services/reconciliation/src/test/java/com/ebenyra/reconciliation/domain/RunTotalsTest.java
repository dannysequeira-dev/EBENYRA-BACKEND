package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The verdict of a run is decided by its counters alone. */
class RunTotalsTest {

    @Test
    void aRecoveryRunWithAnyWalletThatWasNotExaminedIsInconclusiveWhateverElseItFound() {
        assertThat(new RunTotals(0, 0, 1, 1, 0, 0).recoveryStatus()).isEqualTo(RunStatus.INCONCLUSIVE);
        assertThat(new RunTotals(0, 1, 0, 1, 0, 0).recoveryStatus()).isEqualTo(RunStatus.INCONCLUSIVE);
        assertThat(new RunTotals(0, 0, 0, 1, 0, 1).recoveryStatus()).isEqualTo(RunStatus.INCONCLUSIVE);
        assertThat(new RunTotals(0, 0, 0, 0, 2, 1).recoveryStatus()).isEqualTo(RunStatus.INCONCLUSIVE);
    }

    @Test
    void aRecoveryRunThatExaminedEveryWalletIsDiscrepantOrPassed() {
        assertThat(new RunTotals(3, 0, 0, 1, 0, 0).recoveryStatus()).isEqualTo(RunStatus.DISCREPANCIES);
        assertThat(new RunTotals(3, 0, 0, 0, 1, 0).recoveryStatus()).isEqualTo(RunStatus.DISCREPANCIES);
        assertThat(new RunTotals(3, 0, 0, 0, 0, 0).recoveryStatus()).isEqualTo(RunStatus.PASSED);
    }

    @Test
    void aRoutineRunStillReportsADiscrepancyBesideUnfinishedWork() {
        assertThat(new RunTotals(0, 1, 0, 1, 0, 0).status()).isEqualTo(RunStatus.DISCREPANCIES);
    }
}
