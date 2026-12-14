package com.ebenyra.reconciliation.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Translates reconciliation facts to the versioned outbox contract of this producer. */
@Component
public class OutboxReconciliationEvents implements ReconciliationEvents {

    private final OutboxWriter outbox;

    public OutboxReconciliationEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void runFinished(Scope scope, UUID runId, RunStatus status, RunTotals totals) {
        outbox.append(
                scope,
                eventType(status),
                "ReconciliationRun",
                runId,
                1L,
                Map.of(
                        "status",
                        status.name(),
                        "discrepantWallets",
                        totals.discrepant(),
                        "orphanAccounts",
                        totals.orphans()));
    }

    @Override
    public void discrepancyOpened(Scope scope, UUID discrepancyId, UUID walletId, Evaluator.Kind kind) {
        outbox.append(
                scope,
                "DiscrepancyOpened",
                "Discrepancy",
                discrepancyId,
                1L,
                walletId == null
                        ? Map.of("kind", kind.name())
                        : Map.of("walletId", walletId.toString(), "kind", kind.name()));
    }

    private static String eventType(RunStatus status) {
        return switch (status) {
            case PASSED -> "ReconciliationPassed";
            case DISCREPANCIES -> "ReconciliationFailed";
            case INCONCLUSIVE, FAILED, RUNNING -> "ReconciliationInconclusive";
        };
    }
}
