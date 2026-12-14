package com.ebenyra.reconciliation.application;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.InFlightOperations;
import com.ebenyra.reconciliation.application.port.LedgerSource;
import com.ebenyra.reconciliation.application.port.ReconciliationEvents;
import com.ebenyra.reconciliation.application.port.ReconciliationMetrics;
import com.ebenyra.reconciliation.application.port.ReconciliationRuns;
import com.ebenyra.reconciliation.application.port.RecoveryControlEvidence;
import com.ebenyra.reconciliation.application.port.RecoverySources;
import com.ebenyra.reconciliation.application.port.WalletFreeze;
import com.ebenyra.reconciliation.application.port.WalletSource;
import com.ebenyra.reconciliation.domain.Discrepancy;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.HoldCheck;
import com.ebenyra.reconciliation.domain.JournalFact;
import com.ebenyra.reconciliation.domain.OpenOperations;
import com.ebenyra.reconciliation.domain.Orphan;
import com.ebenyra.reconciliation.domain.Orphans;
import com.ebenyra.reconciliation.domain.PlayerCashAccount;
import com.ebenyra.reconciliation.domain.QuarantineProposal;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RecordedOperation;
import com.ebenyra.reconciliation.domain.RecoveryEvaluator;
import com.ebenyra.reconciliation.domain.RecoveryReading;
import com.ebenyra.reconciliation.domain.RecoveryRunEvidence;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.RunTotals;
import com.ebenyra.reconciliation.domain.WalletEvidence;
import com.ebenyra.reconciliation.domain.WalletHolds;
import com.ebenyra.reconciliation.domain.WalletReading;
import com.ebenyra.reconciliation.domain.WalletSnapshot;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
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
public class ReconciliationService implements com.ebenyra.reconciliation.application.schedule.RoutineSweepService.Runs {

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
    private final RecoverySources recovery;
    private final RecoveryControlEvidence evidence;
    private final AdmissionGate epochs;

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
        this(
                wallets,
                ledger,
                operations,
                freezer,
                runs,
                events,
                metrics,
                transaction,
                parallelism,
                attempts,
                retryDelay,
                null,
                null,
                null);
    }

    /** With the sources and the evidence channel that a recovery run needs. */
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
            Duration retryDelay,
            RecoverySources recovery,
            RecoveryControlEvidence evidence,
            AdmissionGate epochs) {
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
        this.recovery = recovery;
        this.evidence = evidence;
        this.epochs = epochs;
    }

    private static final class Tally {
        private final boolean recovering;

        private Tally(boolean recovering) {
            this.recovering = recovering;
        }

        private final AtomicInteger consistent = new AtomicInteger();
        private final AtomicInteger inFlight = new AtomicInteger();
        private final AtomicInteger inconclusive = new AtomicInteger();
        private final AtomicInteger discrepant = new AtomicInteger();
        private final AtomicInteger orphans = new AtomicInteger();
        private final AtomicInteger uncertain = new AtomicInteger();
        /** One {@code KIND:identifier} per finding that was recorded. */
        private final ConcurrentLinkedQueue<String> found = new ConcurrentLinkedQueue<>();
        /** The pending operations that the readings of the run listed, from the reading each wallet was judged by. */
        private final java.util.Set<UUID> pending = java.util.concurrent.ConcurrentHashMap.newKeySet();

        private RunTotals totals() {
            return new RunTotals(
                    consistent.get(),
                    inFlight.get(),
                    inconclusive.get(),
                    discrepant.get(),
                    orphans.get(),
                    uncertain.get());
        }
    }

    @Override
    public ReconciliationRun run(Scope scope, String requestedBy) {
        return execute(scope, requestedBy, null).run();
    }

    /** What a recovery run found, and what became of its evidence. */
    public record RecoveryRunResult(
            ReconciliationRun run,
            long epoch,
            UUID incidentId,
            long checkpointSequence,
            int uncertain,
            int findings,
            String evidenceDigest,
            boolean evidenceKept,
            String evidenceReceipt) {}

    private record Binding(UUID incidentId, long epoch, long checkpointSequence) {}

    /** @param runSequence the ticket that the run holds; 0 when the control plane issued none */
    private record Executed(UUID runId, ReconciliationRun run, Tally tally, RunStatus status, long runSequence) {}

    /**
     * A run for a recovery. It is bound to the incident, to the epoch of the lease that this service
     * holds and to the checkpoint that was restored, reads what the owners state about every
     * operation as well as the money, and hands its evidence to the control plane. It never
     * corrects anything either. Evidence that the control plane did not keep is stated, not hidden.
     */
    public RecoveryRunResult recoveryRun(Scope scope, String requestedBy, UUID incidentId, long checkpointSequence) {
        if (recovery == null || evidence == null || epochs == null) {
            throw new IllegalStateException("This service has no recovery sources");
        }
        Binding binding = new Binding(incidentId, epochs.currentEpoch(), checkpointSequence);
        Executed executed = execute(scope, requestedBy, binding);
        RunTotals totals = executed.tally().totals();
        if (executed.runSequence() == 0) {
            // Without a ticket nothing orders this run among the others of its scope, so nothing is stated: the run
            // is FAILED here and the control plane keeps no evidence of it.
            return new RecoveryRunResult(
                    executed.run(),
                    binding.epoch(),
                    incidentId,
                    checkpointSequence,
                    totals.uncertain(),
                    executed.tally().found.size(),
                    null,
                    false,
                    "NO_TICKET");
        }
        RecoveryRunEvidence stated = new RecoveryRunEvidence(
                incidentId,
                binding.epoch(),
                checkpointSequence,
                RecoveryRunEvidence.scopeOf(scope),
                executed.runId(),
                executed.runSequence(),
                executed.status(),
                totals,
                statedFindings(executed.status(), executed.tally()),
                statedPending(executed.status(), executed.tally()));
        RecoveryControlEvidence.Receipt receipt = evidence.submit(incidentId, stated.statement());
        return new RecoveryRunResult(
                executed.run(),
                binding.epoch(),
                incidentId,
                checkpointSequence,
                totals.uncertain(),
                executed.tally().found.size(),
                stated.digest(),
                receipt.kept(),
                receipt.detail());
    }

    private Executed execute(Scope scope, String requestedBy, Binding binding) {
        UUID runId = UUID.randomUUID();
        transaction.admittedRun(AdmissionMode.RECONCILE, () -> {
            if (binding == null) {
                runs.start(runId, scope, requestedBy);
            } else {
                runs.startRecovery(
                        runId, scope, requestedBy, binding.incidentId(), binding.epoch(), binding.checkpointSequence());
            }
        });
        Tally tally = new Tally(binding != null);
        long runSequence = 0;
        if (binding != null) {
            // The ticket comes before the run reads anything, so that a run that began later holds a higher one. The
            // run is already RUNNING, so no other recovery run of this incident and scope can start meanwhile. The
            // control plane is called outside any database transaction.
            RecoveryControlEvidence.Ticket ticket = evidence.ticket(binding.incidentId(), scope);
            if (ticket.issued()) {
                runSequence = ticket.sequence();
            } else {
                // Never PASSED and never silently unserialized: the run says that it could not be ordered.
                LOG.error("No ticket for recovery run {}: {}", runId, ticket.detail());
                finish(runId, scope, RunStatus.FAILED, tally, binding, 0);
                ReconciliationRun failed = runs.find(scope, runId).orElseThrow(Problem::notFound);
                return new Executed(runId, failed, tally, RunStatus.FAILED, 0);
            }
        }
        RunStatus status;
        try {
            // Order matters: a wallet exists before its first operation and before its first journal, so
            // every wallet that Transactions records, and every reference that the Ledger lists, now
            // belongs to a wallet that the later wallet listing contains, unless it is lost or an orphan.
            List<UUID> recorded = binding == null ? List.of() : recovery.recordedWallets(scope);
            List<PlayerCashAccount> accounts = ledger.accounts(scope);
            List<UUID> walletIds = wallets.walletIds(scope);
            Map<UUID, CurrencyUnit> currencies = checkAll(runId, scope, walletIds, tally, binding != null);
            Set<UUID> listed = new HashSet<>(walletIds);
            for (UUID unknown : recorded) {
                if (!listed.contains(unknown)) {
                    // Its pending operations are read too: the Wallet forgot the wallet, not Transactions its
                    // operations.
                    tally.pending.addAll(pending(operations.open(scope, unknown)));
                    reportUnknownWallet(runId, scope, unknown, tally);
                }
            }
            for (Orphan orphan : Orphans.find(accounts, currencies)) {
                report(runId, scope, orphan, tally);
            }
            status = binding == null ? tally.totals().status() : tally.totals().recoveryStatus();
        } catch (RuntimeException e) {
            // Whatever was already found stays recorded; the run itself proves nothing.
            LOG.error("Reconciliation run {} failed", runId, e);
            status = RunStatus.FAILED;
        }
        if (binding != null && status != RunStatus.FAILED && !stillInEpoch(binding)) {
            // Evidence of another epoch is no evidence of this one.
            LOG.error("The recovery epoch changed during run {}", runId);
            status = RunStatus.FAILED;
        }
        if (binding != null && status != RunStatus.FAILED && RecoveryRunEvidence.tooManyPending(tally.pending.size())) {
            LOG.error(
                    "Run {} read {} pending operations, more than one statement can carry",
                    runId,
                    tally.pending.size());
            status = RunStatus.FAILED;
        }
        if (binding != null && status != RunStatus.FAILED && RecoveryRunEvidence.tooMany(tally.found.size())) {
            // A statement of that many findings would be refused by the control plane for ever. A failed run is
            // stated without them and blocks the incident, which is the safe way to say that nothing can be judged.
            LOG.error("Run {} has {} findings, more than one statement can carry", runId, tally.found.size());
            status = RunStatus.FAILED;
        }
        finish(runId, scope, status, tally, binding, runSequence);
        ReconciliationRun finished = runs.find(scope, runId).orElseThrow(Problem::notFound);
        return new Executed(runId, finished, tally, status, runSequence);
    }

    /** A run that failed because it found more than a statement can carry states none of them. */
    private static List<String> statedFindings(RunStatus status, Tally tally) {
        return status == RunStatus.FAILED && RecoveryRunEvidence.tooMany(tally.found.size())
                ? List.of()
                : List.copyOf(tally.found);
    }

    /** A run that failed because it read more pending operations than a statement can carry states none of them. */
    private static List<UUID> statedPending(RunStatus status, Tally tally) {
        return status == RunStatus.FAILED && RecoveryRunEvidence.tooManyPending(tally.pending.size())
                ? List.of()
                : List.copyOf(tally.pending);
    }

    private boolean stillInEpoch(Binding binding) {
        try {
            return epochs.currentEpoch() == binding.epoch();
        } catch (Problem lost) {
            return false;
        }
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
    private Map<UUID, CurrencyUnit> checkAll(
            UUID runId, Scope scope, List<UUID> walletIds, Tally tally, boolean recovering) {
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
                        currencies.put(walletId, check(runId, scope, walletId, tally, recovering));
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
                Evaluator.Kind.ORPHAN_LEDGER_ACCOUNT,
                QuarantineProposal.NONE,
                tally);
        tally.orphans.incrementAndGet();
        LOG.error("Orphan player cash account {} {} in run {}", orphan.accountRef(), orphan.currency(), runId);
        if (orphan.walletId() != null) {
            freeze(runId, scope, orphan.walletId(), false, tally);
        }
    }

    /**
     * Transactions depends on a wallet that the Wallet does not list: a restored Wallet forgot it. Nothing can be
     * compared and nothing can be frozen, so it is a finding that no run passes over.
     */
    private void reportUnknownWallet(UUID runId, Scope scope, UUID walletId, Tally tally) {
        Evaluator.Finding finding = new Evaluator.Finding(
                Evaluator.Kind.MISSING_EFFECT,
                null,
                "Transactions records operations for wallet " + walletId + ", which the Wallet does not know");
        record(
                scope,
                () -> runs.recordFinding(runId, scope, walletId, finding),
                walletId,
                finding.kind(),
                QuarantineProposal.digestOf(finding.proposal()),
                tally);
        tally.discrepant.incrementAndGet();
        LOG.error("Wallet {} is recorded by Transactions and unknown to the Wallet in run {}", walletId, runId);
    }

    private void finish(UUID runId, Scope scope, RunStatus status, Tally tally, Binding binding, long runSequence) {
        RunTotals totals = tally.totals();
        transaction.admittedRun(AdmissionMode.RECONCILE, () -> {
            if (binding == null) {
                runs.finish(runId, status, totals);
            } else {
                runs.finishRecovery(
                        runId,
                        status,
                        totals,
                        tally.found.size(),
                        runSequence,
                        // A run without a ticket states nothing, so it has no digest either.
                        runSequence == 0
                                ? null
                                : new RecoveryRunEvidence(
                                                binding.incidentId(),
                                                binding.epoch(),
                                                binding.checkpointSequence(),
                                                RecoveryRunEvidence.scopeOf(scope),
                                                runId,
                                                runSequence,
                                                status,
                                                totals,
                                                statedFindings(status, tally),
                                                statedPending(status, tally))
                                        .digest());
            }
            events.runFinished(scope, runId, status, totals);
        });
        metrics.runFinished(status);
    }

    /**
     * @param inFlight unfinished work that still advances; in a routine run this includes blocked work
     * @param uncertain blocked work, counted apart in a recovery run
     */
    private record Checked(
            List<Evaluator.Finding> findings, boolean inFlight, boolean uncertain, java.util.Set<UUID> pending) {}

    private record Evaluation(CurrencyUnit currency, Optional<Checked> checked) {}

    private CurrencyUnit check(UUID runId, Scope scope, UUID walletId, Tally tally, boolean recovering) {
        Evaluation first = stableEvaluation(scope, walletId, recovering);
        if (first.checked().isEmpty()) {
            tally.inconclusive.incrementAndGet();
            return first.currency();
        }
        Checked result = first.checked().get();
        // The pending operations of the reading that the verdict of this wallet rests on.
        tally.pending.addAll(result.pending());
        if (!result.findings().isEmpty()) {
            // A freeze stops the player, so the drift must reproduce on a second reading.
            Optional<Checked> second =
                    stableEvaluation(scope, walletId, recovering).checked();
            if (second.isEmpty() || second.get().findings().isEmpty()) {
                tally.inconclusive.incrementAndGet();
            } else {
                tally.pending.addAll(second.get().pending());
                report(runId, scope, walletId, second.get().findings(), tally);
                tally.discrepant.incrementAndGet();
            }
        } else if (result.uncertain()) {
            tally.uncertain.incrementAndGet();
        } else if (result.inFlight()) {
            tally.inFlight.incrementAndGet();
        } else {
            tally.consistent.incrementAndGet();
        }
        return first.currency();
    }

    /** Evidence is committed before the freeze, so that a failed freeze cannot lose it. */
    private void report(UUID runId, Scope scope, UUID walletId, List<Evaluator.Finding> findings, Tally tally) {
        for (Evaluator.Finding finding : findings) {
            record(
                    scope,
                    () -> runs.recordFinding(runId, scope, walletId, finding),
                    walletId,
                    finding.kind(),
                    QuarantineProposal.digestOf(finding.proposal()),
                    tally);
        }
        LOG.error("Wallet {} disagrees with the Ledger in run {}; freezing it", walletId, runId);
        // A freeze that a regression made necessary starts the sequence that the wallet is judged by from now on:
        // a governed release of it later is not a regression.
        freeze(
                runId,
                scope,
                walletId,
                findings.stream().anyMatch(finding -> finding.kind() == Evaluator.Kind.FREEZE_REGRESSION),
                tally);
    }

    /** Each finding commits with its fact; it is counted only once it is committed. */
    private void record(
            Scope scope, Supplier<UUID> insert, UUID walletId, Evaluator.Kind kind, String proposal, Tally tally) {
        UUID recorded = transaction.admittedCall(AdmissionMode.RECONCILE, () -> {
            UUID id = insert.get();
            events.discrepancyOpened(scope, id, walletId, kind);
            return id;
        });
        tally.found.add(kind.name() + ":" + recorded + ":" + proposal);
        metrics.discrepancyRecorded(kind);
    }

    /**
     * The freeze is the one thing that a run changes. It is admitted as a freeze in every phase, and
     * the sequence that the Wallet confirms is remembered, so that a freeze lost in a restore of the
     * Wallet can be found later.
     */
    private void freeze(UUID runId, Scope scope, UUID walletId, boolean baseline, Tally tally) {
        freezer.freeze(scope, walletId, "Reconciliation run " + runId);
        long read = 0;
        if (recovery != null) {
            try {
                read = recovery.walletEvidence(scope, walletId).freezeSequence();
            } catch (RuntimeException unreadable) {
                // A routine run froze the wallet already and states nothing about a recovery: a Wallet that cannot
                // give its freeze evidence now must not fail it. A recovery run needs the evidence and fails.
                if (tally.recovering) {
                    throw unreadable;
                }
                LOG.warn(
                        "The freeze evidence of wallet {} could not be read after a routine freeze",
                        walletId,
                        unreadable);
            }
        }
        long sequence = read;
        transaction.admittedRun(AdmissionMode.FREEZE, () -> {
            runs.markFrozen(runId, walletId);
            if (sequence > 0) {
                runs.recordFreeze(scope, walletId, runId, sequence, baseline);
            }
        });
    }

    /**
     * Reads wallet, holds, journals, open operations and obligations, then the wallet version again. A movement is always
     * written after its journal, so with an unchanged version the readings are consistent enough to
     * compare. An empty result means the wallet kept changing.
     *
     * <p>A recovery run also reads what Transactions recorded before it reads the owners, the identity of
     * what the owners hold in the same snapshot as the holds, and what Transactions recorded again at
     * the end.
     */
    private Evaluation stableEvaluation(Scope scope, UUID walletId, boolean recovering) {
        CurrencyUnit currency = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            List<RecordedOperation> recordedBefore =
                    recovering ? recovery.recordedOperations(scope, walletId) : List.of();
            switch (wallets.read(scope, walletId)) {
                case WalletReading.Torn torn -> currency = torn.currency();
                case WalletReading.Stable stable -> {
                    WalletSnapshot before = stable.snapshot();
                    currency = before.currency();
                    WalletHolds holds = wallets.holds(scope, walletId, currency);
                    WalletEvidence walletEvidence = recovering ? recovery.walletEvidence(scope, walletId) : null;
                    List<JournalFact> facts = recovering ? recovery.journalFacts(scope, walletId, currency) : List.of();
                    var journals = ledger.journals(scope, walletId, currency);
                    var open = operations.open(scope, walletId);
                    var obligations = operations.obligations(scope, walletId, currency);
                    List<RecordedOperation> recordedAfter =
                            recovering ? recovery.recordedOperations(scope, walletId) : List.of();
                    boolean sameSnapshot = holds.version() == before.version()
                            && (walletEvidence == null || walletEvidence.version() == before.version())
                            && wallets.version(scope, walletId) == before.version();
                    if (sameSnapshot) {
                        Evaluator.Result money = Evaluator.evaluate(
                                currency, before.available(), before.held(), before.movements(), journals, open);
                        List<Evaluator.Finding> findings = new ArrayList<>(money.findings());
                        findings.addAll(HoldCheck.check(holds, obligations));
                        if (recovering) {
                            findings.addAll(RecoveryEvaluator.evaluate(new RecoveryReading(
                                    recordedBefore,
                                    recordedAfter,
                                    walletEvidence,
                                    facts,
                                    holds,
                                    obligations,
                                    runs.recordedFreezeSequence(scope, walletId))));
                            boolean advancing =
                                    money.inFlight() || !open.advancing().isEmpty();
                            return new Evaluation(
                                    currency,
                                    Optional.of(new Checked(
                                            findings, advancing, !open.blocked().isEmpty(), pending(open))));
                        }
                        // Blocked work with nothing yet to contradict it is uncertain, not agreement.
                        boolean unfinished = money.inFlight()
                                || !open.blocked().isEmpty()
                                || !open.advancing().isEmpty();
                        return new Evaluation(
                                currency, Optional.of(new Checked(findings, unfinished, false, pending(open))));
                    }
                }
            }
            if (attempt < attempts) {
                pause(retryDelay.multipliedBy(attempt));
            }
        }
        return new Evaluation(currency, Optional.empty());
    }

    /** Every operation that Transactions lists as pending for the wallet: those that advance and those that wait. */
    private static java.util.Set<UUID> pending(OpenOperations open) {
        java.util.Set<UUID> all = new HashSet<>(open.advancing());
        all.addAll(open.blocked());
        return all;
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
