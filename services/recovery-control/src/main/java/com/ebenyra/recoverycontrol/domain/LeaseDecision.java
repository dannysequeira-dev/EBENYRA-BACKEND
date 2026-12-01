package com.ebenyra.recoverycontrol.domain;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/** What a gate report counts for, and when new money intents may enter again. */
public final class LeaseDecision {

    /** The owners open their gates first, so that Transactions takes new intents last. */
    private static final Set<Participant> BEFORE_INTAKE =
            EnumSet.of(Participant.LEDGER, Participant.WALLET, Participant.RECONCILIATION);

    private LeaseDecision() {}

    /**
     * The gate phase that a report acknowledges, if it counts. It counts only for the current epoch
     * and only while the control plane waits for exactly that phase.
     */
    public static Optional<GateReport.GatePhase> acknowledgement(ControlHead head, GateReport report) {
        if (head.incident().isEmpty() || report.gateEpoch() != head.epoch().value()) {
            return Optional.empty();
        }
        GateReport.GatePhase awaited = switch (head.phase()) {
            case FENCING -> GateReport.GatePhase.FENCED;
            case RESTORING -> GateReport.GatePhase.REASSERTING;
            case OPEN -> GateReport.GatePhase.OPEN;
            default -> null;
        };
        return Optional.ofNullable(awaited).filter(phase -> phase == report.gatePhase());
    }

    public static boolean opensIntake(ControlHead head, Set<Participant> openGates) {
        return head.phase() == RecoveryPhase.OPEN && !head.intake() && openGates.containsAll(BEFORE_INTAKE);
    }
}
