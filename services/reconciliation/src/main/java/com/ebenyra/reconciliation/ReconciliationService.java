package com.ebenyra.reconciliation;

import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.Scope;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Detects drift between Wallet and Ledger. It never corrects a balance or a journal. A confirmed
 * discrepancy is recorded and the wallet is frozen against new holds.
 */
@Service
public class ReconciliationService {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationService.class);
    private static final int ATTEMPTS = 3;

    private final SourceClient sources;
    private final RunStore store;
    private final TransactionTemplate transaction;
    private final Outbox outbox;
    private final MeterRegistry meters;

    public ReconciliationService(
            SourceClient sources,
            RunStore store,
            TransactionTemplate transaction,
            Outbox outbox,
            MeterRegistry meters) {
        this.sources = sources;
        this.store = store;
        this.transaction = transaction;
        this.outbox = outbox;
        this.meters = meters;
        Gauge.builder("ebenyra.reconciliation.discrepant.wallets", store, RunStore::discrepantWallets)
                .register(meters);
    }

    private static final class Tally {
        private int consistent;
        private int inFlight;
        private int inconclusive;
        private int discrepant;

        private RunView.Status status() {
            if (discrepant > 0) {
                return RunView.Status.DISCREPANCIES;
            }
            // An in-flight wallet is not shown to agree, and it may be blocked for good. Without
            // an approved age threshold (ADR-010) it can never count towards a pass.
            return inconclusive + inFlight > 0 ? RunView.Status.INCONCLUSIVE : RunView.Status.PASSED;
        }
    }

    public RunView run(Scope scope, String requestedBy) {
        UUID runId = UUID.randomUUID();
        store.start(runId, scope, requestedBy);
        Tally tally = new Tally();
        RunView.Status status;
        try {
            for (UUID walletId : sources.walletIds(scope)) {
                check(runId, scope, walletId, tally);
            }
            status = tally.status();
        } catch (RuntimeException e) {
            // Whatever was already found stays recorded; the run itself proves nothing.
            LOG.error("Reconciliation run {} failed", runId, e);
            status = RunView.Status.FAILED;
        }
        finish(runId, scope, status, tally);
        return store.find(scope, runId).orElseThrow(ApiException::notFound);
    }

    private void finish(UUID runId, Scope scope, RunView.Status status, Tally tally) {
        transaction.executeWithoutResult(tx -> {
            store.finish(runId, status, tally.consistent, tally.inFlight, tally.inconclusive, tally.discrepant);
            outbox.append(
                    scope,
                    eventType(status),
                    "ReconciliationRun",
                    runId,
                    1L,
                    Map.of("status", status.name(), "discrepantWallets", tally.discrepant));
        });
        meters.counter("ebenyra.reconciliation.runs", "status", status.name()).increment();
    }

    private static String eventType(RunView.Status status) {
        return switch (status) {
            case PASSED -> "ReconciliationPassed";
            case DISCREPANCIES -> "ReconciliationFailed";
            case INCONCLUSIVE, FAILED, RUNNING -> "ReconciliationInconclusive";
        };
    }

    private void check(UUID runId, Scope scope, UUID walletId, Tally tally) {
        Optional<Evaluator.Result> first = stableEvaluation(scope, walletId);
        if (first.isEmpty()) {
            tally.inconclusive++;
            return;
        }
        Evaluator.Result result = first.get();
        if (!result.findings().isEmpty()) {
            // Freezing cannot be undone, so the drift must reproduce on a second reading.
            Optional<Evaluator.Result> second = stableEvaluation(scope, walletId);
            if (second.isEmpty() || second.get().findings().isEmpty()) {
                tally.inconclusive++;
                return;
            }
            report(runId, scope, walletId, second.get());
            tally.discrepant++;
        } else if (result.inFlight()) {
            tally.inFlight++;
        } else {
            tally.consistent++;
        }
    }

    /** Evidence is committed before the freeze, so that a failed freeze cannot lose it. */
    private void report(UUID runId, Scope scope, UUID walletId, Evaluator.Result result) {
        transaction.executeWithoutResult(tx -> {
            for (Evaluator.Finding finding : result.findings()) {
                UUID id = store.record(runId, scope, walletId, finding);
                outbox.append(
                        scope,
                        "DiscrepancyOpened",
                        "Discrepancy",
                        id,
                        1L,
                        Map.of(
                                "walletId",
                                walletId.toString(),
                                "kind",
                                finding.kind().name()));
            }
        });
        result.findings()
                .forEach(finding -> meters.counter(
                                "ebenyra.reconciliation.discrepancies",
                                "kind",
                                finding.kind().name())
                        .increment());
        LOG.error("Wallet {} disagrees with the Ledger in run {}; freezing it", walletId, runId);
        sources.freeze(scope, walletId, "Reconciliation run " + runId);
        store.markFrozen(runId, walletId);
    }

    /**
     * Reads wallet, journals, pending operations, then the wallet again. A movement is always written
     * after its journal, so with an unchanged version the three readings are consistent enough to
     * compare. Empty means the wallet kept changing.
     */
    private Optional<Evaluator.Result> stableEvaluation(Scope scope, UUID walletId) {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            SourceClient.WalletSnapshot before = sources.wallet(scope, walletId);
            var journals = sources.journals(scope, walletId, before.currency());
            var pending = sources.pendingOperations(scope, walletId);
            if (sources.wallet(scope, walletId).version() == before.version()) {
                return Optional.of(Evaluator.evaluate(
                        before.currency(), before.available(), before.held(), before.movements(), journals, pending));
            }
        }
        return Optional.empty();
    }
}
