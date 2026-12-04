package com.ebenyra.reconciliation.domain;

/**
 * What a run found, counted per wallet, plus the orphan accounts.
 *
 * @param inFlight wallets whose unfinished work still advances
 * @param uncertain wallets with blocked work, which waits for a person and explains nothing
 */
public record RunTotals(int consistent, int inFlight, int inconclusive, int discrepant, int orphans, int uncertain) {

    public RunTotals(int consistent, int inFlight, int inconclusive, int discrepant, int orphans) {
        this(consistent, inFlight, inconclusive, discrepant, orphans, 0);
    }

    /** The verdict of a run that read everything it set out to read. */
    public RunStatus status() {
        if (discrepant > 0 || orphans > 0) {
            return RunStatus.DISCREPANCIES;
        }
        // An in-flight wallet is not shown to agree, and it may be blocked for good. Without an
        // approved age threshold (ADR-010) it can never count towards a pass.
        return inconclusive + inFlight + uncertain > 0 ? RunStatus.INCONCLUSIVE : RunStatus.PASSED;
    }

    /**
     * The verdict of a recovery run. A wallet that was not shown to agree, or to disagree, makes the whole run
     * inconclusive even when other wallets are discrepant: the control plane lets findings be resolved one by one,
     * and a run that left a wallet unexamined must never read as resolved once they are. Findings that such a run
     * recorded stay recorded and their wallets stay frozen; a later run that examines every wallet states them again.
     */
    public RunStatus recoveryStatus() {
        return inconclusive + inFlight + uncertain > 0 ? RunStatus.INCONCLUSIVE : status();
    }

    /** Orphan accounts are not wallets. */
    public int walletsChecked() {
        return consistent + inFlight + inconclusive + discrepant + uncertain;
    }
}
