package com.ebenyra.reconciliation;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.core.Scope;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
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
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Detects drift between Wallet and Ledger. It never corrects a balance or a journal. A confirmed
 * discrepancy is recorded and the wallet, if one exists, is frozen against new holds.
 */
@Service
public class ReconciliationService {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationService.class);

    private final SourceClient sources;
    private final RunStore store;
    private final TransactionTemplate transaction;
    private final Outbox outbox;
    private final MeterRegistry meters;
    private final ReconciliationProperties settings;

    public ReconciliationService(
            SourceClient sources,
            RunStore store,
            TransactionTemplate transaction,
            Outbox outbox,
            MeterRegistry meters,
            ReconciliationProperties settings) {
        this.sources = sources;
        this.store = store;
        this.transaction = transaction;
        this.outbox = outbox;
        this.meters = meters;
        this.settings = settings;
        Gauge.builder("ebenyra.reconciliation.discrepant.wallets", store, RunStore::discrepantWallets)
                .register(meters);
    }

    private static final class Tally {
        private final AtomicInteger consistent = new AtomicInteger();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger inconclusive = new AtomicInteger();
        private final AtomicInteger discrepant = new AtomicInteger();
        private final AtomicInteger orphans = new AtomicInteger();

        private RunStore.Totals totals() {
            return new RunStore.Totals(
                    consistent.get(), inFlight.get(), inconclusive.get(), discrepant.get(), orphans.get());
        }

        private RunView.Status status() {
            if (discrepant.get() > 0 || orphans.get() > 0) {
                return RunView.Status.DISCREPANCIES;
            }
            // An in-flight wallet is not shown to agree, and it may be blocked for good. Without
            // an approved age threshold (ADR-010) it can never count towards a pass.
            return inconclusive.get() + inFlight.get() > 0 ? RunView.Status.INCONCLUSIVE : RunView.Status.PASSED;
        }
    }

    public RunView run(Scope scope, String requestedBy) {
        UUID runId = UUID.randomUUID();
        store.start(runId, scope, requestedBy);
        Tally tally = new Tally();
        RunView.Status status;
        try {
            // Order matters: a wallet exists before its first journal, so every reference listed now
            // belongs to a wallet that the later wallet listing contains, unless it is an orphan.
            List<SourceClient.LedgerAccount> accounts = sources.ledgerAccounts(scope);
            List<UUID> walletIds = sources.walletIds(scope);
            Map<UUID, CurrencyUnit> currencies = checkAll(runId, scope, walletIds, tally);
            checkOrphans(runId, scope, accounts, currencies, tally);
            status = tally.status();
        } catch (RuntimeException e) {
            // Whatever was already found stays recorded; the run itself proves nothing.
            LOG.error("Reconciliation run {} failed", runId, e);
            status = RunView.Status.FAILED;
        }
        finish(runId, scope, status, tally.totals());
        return store.find(scope, runId).orElseThrow(ApiException::notFound);
    }

    /** Returns the currency of every wallet. The first failure stops the remaining checks. */
    private Map<UUID, CurrencyUnit> checkAll(UUID runId, Scope scope, List<UUID> walletIds, Tally tally) {
        Map<UUID, CurrencyUnit> currencies = new ConcurrentHashMap<>();
        Semaphore permits = new Semaphore(settings.parallelism());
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

    private void checkOrphans(
            UUID runId,
            Scope scope,
            List<SourceClient.LedgerAccount> accounts,
            Map<UUID, CurrencyUnit> currencies,
            Tally tally) {
        Map<String, UUID> byReference =
                currencies.keySet().stream().collect(Collectors.toMap(UUID::toString, Function.identity()));
        for (SourceClient.LedgerAccount account : accounts) {
            Optional<UUID> wallet = Optional.ofNullable(byReference.get(account.accountRef()));
            if (wallet.isPresent() && currencies.get(wallet.get()).code().equals(account.currency())) {
                continue;
            }
            String detail = wallet.isPresent()
                    ? "Player cash lines in a currency the wallet does not hold"
                    : "Player cash lines that match no wallet of the scope";
            record(
                    scope,
                    () -> List.of(store.recordOrphan(
                            runId, scope, wallet.orElse(null), account.accountRef(), account.currency(), detail)),
                    wallet.orElse(null),
                    Evaluator.Kind.ORPHAN_LEDGER_ACCOUNT);
            tally.orphans.incrementAndGet();
            LOG.error("Orphan player cash account {} {} in run {}", account.accountRef(), account.currency(), runId);
            if (wallet.isPresent()) {
                freeze(runId, scope, wallet.get());
            }
        }
    }

    private void finish(UUID runId, Scope scope, RunView.Status status, RunStore.Totals totals) {
        transaction.executeWithoutResult(tx -> {
            store.finish(runId, status, totals);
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
            record(scope, () -> List.of(store.record(runId, scope, walletId, finding)), walletId, finding.kind());
        }
        LOG.error("Wallet {} disagrees with the Ledger in run {}; freezing it", walletId, runId);
        freeze(runId, scope, walletId);
    }

    private void record(Scope scope, Supplier<List<UUID>> insert, UUID walletId, Evaluator.Kind kind) {
        transaction.executeWithoutResult(tx -> insert.get()
                .forEach(id -> outbox.append(
                        scope,
                        "DiscrepancyOpened",
                        "Discrepancy",
                        id,
                        1L,
                        walletId == null
                                ? Map.of("kind", kind.name())
                                : Map.of("walletId", walletId.toString(), "kind", kind.name()))));
        meters.counter("ebenyra.reconciliation.discrepancies", "kind", kind.name())
                .increment();
    }

    private void freeze(UUID runId, Scope scope, UUID walletId) {
        sources.freeze(scope, walletId, "Reconciliation run " + runId);
        store.markFrozen(runId, walletId);
    }

    /**
     * Reads wallet, journals, pending operations, then the wallet version again. A movement is always
     * written after its journal, so with an unchanged version the readings are consistent enough to
     * compare. An empty result means the wallet kept changing.
     */
    private Evaluation stableEvaluation(Scope scope, UUID walletId) {
        CurrencyUnit currency = null;
        for (int attempt = 1; attempt <= settings.attempts(); attempt++) {
            SourceClient.WalletSnapshot before = sources.wallet(scope, walletId);
            currency = before.currency();
            if (!before.torn()) {
                var journals = sources.journals(scope, walletId, currency);
                var pending = sources.pendingOperations(scope, walletId);
                if (sources.walletVersion(scope, walletId) == before.version()) {
                    return new Evaluation(
                            currency,
                            Optional.of(Evaluator.evaluate(
                                    currency,
                                    before.available(),
                                    before.held(),
                                    before.movements(),
                                    journals,
                                    pending)));
                }
            }
            if (attempt < settings.attempts()) {
                pause(settings.retryDelay().multipliedBy(attempt));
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
