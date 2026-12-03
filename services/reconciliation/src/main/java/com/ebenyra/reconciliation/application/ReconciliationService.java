package com.ebenyra.reconciliation.application;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.Discrepancy;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.HoldCheck;
import com.ebenyra.reconciliation.domain.Orphan;
import com.ebenyra.reconciliation.domain.Orphans;
import com.ebenyra.reconciliation.domain.PlayerCashAccount;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import com.ebenyra.reconciliation.domain.WalletSnapshot;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/**
 * Detects drift between Wallet and Ledger. It never corrects a balance or a journal. A confirmed
 * discrepancy is recorded and the wallet, if one exists, is frozen against new holds. No remote call
 * happens inside a transaction.
 */
public class ReconciliationService {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationService.class);

    private final WalletSource wallets;
    private final LedgerSource ledger;
    private final InFlightOperations operations;
    private final WalletFreeze freezer;
    private final ReconciliationRuns runs;
    private final ReconciliationEvents events;
    private final ReconciliationMetrics metrics;
    private final UnitOfWork transaction;
    private final int parallelism;
    private final int attempts;
    private final Duration retryDelay;

    public ReconciliationService(
            WalletSource wallets,
            LedgerSource ledger,
            InFlightOperations operations,
            WalletFreeze freezer,
            ReconciliationRuns runs,
            ReconciliationEvents events,
            ReconciliationMetrics metrics,
            UnitOfWork transaction,
            int parallelism,
            int attempts,
            Duration retryDelay) {
        this.wallets = wallets;
        this.ledger = ledger;
        this.operations = operations;
        this.freezer = freezer;
        this.runs = runs;
        this.events = events;
        this.metrics = metrics;
        this.transaction = transaction;
        this.parallelism = parallelism;
        this.attempts = attempts;
        this.retryDelay = retryDelay;
    }

    private static final class Tally {
        private final AtomicInteger consistent = new AtomicInteger();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger inconclusive = new AtomicInteger();
        private final AtomicInteger discrepant = new AtomicInteger();
        private final AtomicInteger orphans = new AtomicInteger();

        private RunTotals totals() {
            return new RunTotals(consistent.get(), inFlight.get(), inconclusive.get(), discrepant.get(), orphans.get());
        }
    }

    public ReconciliationRun run(Scope scope, String requestedBy) {
        UUID runId = UUID.randomUUID();
        transaction.admittedRun(AdmissionMode.RECONCILE, () -> runs.start(runId, scope, requestedBy));
        Tally tally = new Tally();
        RunStatus status;
        try {
            // Order matters: a wallet exists before its first journal, so every reference listed now
            // belongs to a wallet that the later wallet listing contains, unless it is an orphan.
            List<PlayerCashAccount> accounts = ledger.accounts(scope);
            List<UUID> walletIds = wallets.walletIds(scope);
            Map<UUID, CurrencyUnit> currencies = checkAll(runId, scope, walletIds, tally);
            for (Orphan orphan : Orphans.find(accounts, currencies)) {
                report(runId, scope, orphan, tally);
            }
            status = tally.totals().status();
        } catch (RuntimeException e) {
            // Whatever was already found stays recorded; the run itself proves nothing.
            LOG.error("Reconciliation run {} failed", runId, e);
            status = RunStatus.FAILED;
        }
        finish(runId, scope, status, tally.totals());
        return runs.find(scope, runId).orElseThrow(Problem::notFound);
    }

    public Optional<ReconciliationRun> find(Scope scope, UUID runId) {
        return runs.find(scope, runId);
    }

    public List<Discrepancy> discrepancies(Scope scope, int limit) {
        return runs.discrepancies(scope, limit);
    }

    /** No resolution workflow exists, so every wallet ever found discrepant is still open. */
    public long discrepantWallets() {
        return runs.discrepantWallets();
    }

    /** Returns the currency of every wallet. The first failure stops the remaining checks. */
    private Map<UUID, CurrencyUnit> checkAll(UUID runId, Scope scope, List<UUID> walletIds, Tally tally) {
        Map<UUID, CurrencyUnit> currencies = new ConcurrentHashMap<>();
        Semaphore permits = new Semaphore(parallelism);
        AtomicBoolean failed = new AtomicBoolean();
        Map<String, String> logContext = MDC.getCopyOfContextMap();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> checks = new ArrayList<>();
            for (UUID walletId : walletIds) {
                permits.acquireUninterruptibly();
                if (failed.get()) {
                    permits.release();
                    break;
                }
                checks.add(executor.submit(() -> {
                    if (logContext != null) {
                        MDC.setContextMap(logContext);
                    }
                    try {
                        currencies.put(walletId, check(runId, scope, walletId, tally));
                    } catch (RuntimeException e) {
                        failed.set(true);
                        throw e;
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (Future<?> check : checks) {
                await(check);
            }
        }
        return currencies;
    }

    private static void await(Future<?> check) {
        try {
            check.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException("A wallet check failed", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The run was interrupted", e);
        }
    }

    private void report(UUID runId, Scope scope, Orphan orphan, Tally tally) {
        record(
                scope,
                () -> runs.recordOrphan(runId, scope, orphan),
                orphan.walletId(),
                Evaluator.Kind.ORPHAN_LEDGER_ACCOUNT);
        tally.orphans.incrementAndGet();
        LOG.error("Orphan player cash account {} {} in run {}", orphan.accountRef(), orphan.currency(), runId);
        if (orphan.walletId() != null) {
            freeze(runId, scope, orphan.walletId());
        }
    }

    private void finish(UUID runId, Scope scope, RunStatus status, RunTotals totals) {
        transaction.admittedRun(AdmissionMode.RECONCILE, () -> {
            runs.finish(runId, status, totals);
            events.runFinished(scope, runId, status, totals);
        });
        metrics.runFinished(status);
    }

    private record Evaluation(CurrencyUnit currency, Optional<Evaluator.Result> result) {}

    private CurrencyUnit check(UUID runId, Scope scope, UUID walletId, Tally tally) {
        Evaluation first = stableEvaluation(scope, walletId);
        if (first.result().isEmpty()) {
            tally.inconclusive.incrementAndGet();
            return first.currency();
        }
        Evaluator.Result result = first.result().get();
        if (!result.findings().isEmpty()) {
            // A freeze stops the player, so the drift must reproduce on a second reading.
            Optional<Evaluator.Result> second =
                    stableEvaluation(scope, walletId).result();
            if (second.isEmpty() || second.get().findings().isEmpty()) {
                tally.inconclusive.incrementAndGet();
            } else {
                report(runId, scope, walletId, second.get());
                tally.discrepant.incrementAndGet();
            }
        } else if (result.inFlight()) {
            tally.inFlight.incrementAndGet();
        } else {
            tally.consistent.incrementAndGet();
        }
        return first.currency();
    }

    /** Evidence is committed before the freeze, so that a failed freeze cannot lose it. */
    private void report(UUID runId, Scope scope, UUID walletId, Evaluator.Result result) {
        for (Evaluator.Finding finding : result.findings()) {
            record(scope, () -> runs.recordFinding(runId, scope, walletId, finding), walletId, finding.kind());
        }
        LOG.error("Wallet {} disagrees with the Ledger in run {}; freezing it", walletId, runId);
        freeze(runId, scope, walletId);
    }

    /** Each finding commits with its fact; it is counted only once it is committed. */
    private void record(Scope scope, Supplier<UUID> insert, UUID walletId, Evaluator.Kind kind) {
        transaction.admittedRun(
                AdmissionMode.RECONCILE, () -> events.discrepancyOpened(scope, insert.get(), walletId, kind));
        metrics.discrepancyRecorded(kind);
    }

    private void freeze(UUID runId, Scope scope, UUID walletId) {
        freezer.freeze(scope, walletId, "Reconciliation run " + runId);
        transaction.admittedRun(AdmissionMode.FREEZE, () -> runs.markFrozen(runId, walletId));
    }

    /**
     * Reads wallet, holds, journals, open operations and obligations, then the wallet version again. A movement is always
     * written after its journal, so with an unchanged version the readings are consistent enough to
     * compare. An empty result means the wallet kept changing.
     */
    private Evaluation stableEvaluation(Scope scope, UUID walletId) {
        CurrencyUnit currency = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            switch (wallets.read(scope, walletId)) {
                case WalletReading.Torn torn -> currency = torn.currency();
                case WalletReading.Stable stable -> {
                    WalletSnapshot before = stable.snapshot();
                    currency = before.currency();
                    WalletHolds holds = wallets.holds(scope, walletId, currency);
                    var journals = ledger.journals(scope, walletId, currency);
                    var open = operations.open(scope, walletId);
                    var obligations = operations.obligations(scope, walletId, currency);
                    if (holds.version() == before.version() && wallets.version(scope, walletId) == before.version()) {
                        Evaluator.Result money = Evaluator.evaluate(
                                currency, before.available(), before.held(), before.movements(), journals, open);
                        List<Evaluator.Finding> findings = new ArrayList<>(money.findings());
                        findings.addAll(HoldCheck.check(holds, obligations));
                        // Blocked work with nothing yet to contradict it is uncertain, not agreement.
                        boolean unfinished = money.inFlight()
                                || !open.blocked().isEmpty()
                                || !open.advancing().isEmpty();
                        return new Evaluation(currency, Optional.of(new Evaluator.Result(findings, unfinished)));
                    }
                }
            }
            if (attempt < attempts) {
                pause(retryDelay.multipliedBy(attempt));
            }
        }
        return new Evaluation(currency, Optional.empty());
    }

    private static void pause(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The run was interrupted", e);
        }
    }
}
