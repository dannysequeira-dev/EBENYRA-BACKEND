package com.ebenyra.reconciliation.application.schedule;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.SweepAdmission;
import com.ebenyra.reconciliation.application.port.SweepMetrics;
import com.ebenyra.reconciliation.application.port.SweepScopes;
import com.ebenyra.reconciliation.application.port.Sweeps;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.Sweep;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepPrincipal;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Routine reconciliation on a schedule: it runs the ordinary reconciliation of each configured scope, one sweep at a
 * time across every instance, and keeps what happened.
 *
 * <p>What it is not. It is not incident recovery. It never asks for a run ticket, never states evidence to the control
 * plane, never reads the sources that only a recovery run reads, never quarantines or lifts anything, never reopens a
 * fenced service and never changes a balance: it calls the same {@code run} that an operator calls, and a run that the
 * fence does not admit is refused by the fence and the database as it is for anyone. It starts only while this service
 * holds an open lease, and it stops at the first sign that the fence closed. The structure rule of the architecture
 * gate forbids this package to depend on anything of recovery.
 *
 * <p>What it does not claim. A sweep covers exactly the scopes that the deployment lists. It does not discover scopes
 * and it does not detect a restore that nobody declared: a routine run finds drift between the owners, which a restore
 * may or may not cause.
 */
public final class RoutineSweepService {

    private static final Logger LOG = LoggerFactory.getLogger(RoutineSweepService.class);

    /** The ordinary run of a scope. The composition root hands the reconciliation use case in. */
    @FunctionalInterface
    public interface Runs {
        ReconciliationRun run(Scope scope, String requestedBy);
    }

    /**
     * @param scopeTimeout the longest that one attempt of one scope may take
     * @param attempts how many attempts a scope gets before it is an error or a timeout
     * @param backoff pause before the next attempt, multiplied by the attempt that failed
     * @param lease how long the sweep belongs to this instance without a renewal; every attempt of every scope renews it.
     *     A cancelled attempt is interrupted, not stopped: a blocking call may outlive its cancellation, so a retry can
     *     briefly overlap the run that was cancelled (the run ends {@code FAILED} when its calls end)
     */
    public record Settings(Duration scopeTimeout, int attempts, Duration backoff, Duration lease) {

        public Settings {
            if (scopeTimeout == null || scopeTimeout.isZero() || scopeTimeout.isNegative()) {
                throw new IllegalStateException("A scope needs a positive time limit");
            }
            if (attempts < 1 || attempts > 10) {
                throw new IllegalStateException("A scope gets between 1 and 10 attempts");
            }
            if (backoff == null || backoff.isNegative() || backoff.compareTo(Duration.ofMinutes(5)) > 0) {
                throw new IllegalStateException("The backoff is between zero and five minutes");
            }
            // The lease is renewed before every attempt, so it must outlast one attempt and one pause, with room to
            // spare.
            // A lease that ends while an attempt still runs lets another instance start the same scope.
            if (lease == null
                    || lease.compareTo(scopeTimeout.multipliedBy(2).plus(backoff.multipliedBy(attempts))) < 0) {
                throw new IllegalStateException(
                        "The lease of a sweep must outlast two attempts of a scope and the longest pause");
            }
        }
    }

    /** What one tick did. */
    public enum Result {
        /** The fence was not open: nothing started. */
        FENCED,
        /** Another instance holds a sweep: nothing started. */
        HELD_ELSEWHERE,
        /** There is nothing to run. */
        NO_SCOPES,
        /** A sweep ran and ended with the status that it recorded. */
        COMPLETE,
        PARTIAL,
        INTERRUPTED,
        /** The lease was lost to another instance in the middle: this instance wrote nothing more. */
        LOST
    }

    private final Sweeps sweeps;
    private final SweepScopes configured;
    private final SweepAdmission admission;
    private final SweepMetrics metrics;
    private final Runs runs;
    private final ExecutorService executor;
    private final Settings settings;
    private final String instance;
    private volatile boolean stopping;

    public RoutineSweepService(
            Sweeps sweeps,
            SweepScopes configured,
            SweepAdmission admission,
            SweepMetrics metrics,
            Runs runs,
            ExecutorService executor,
            Settings settings,
            String instance) {
        this.sweeps = sweeps;
        this.configured = configured;
        this.admission = admission;
        this.metrics = metrics;
        this.runs = runs;
        this.executor = executor;
        this.settings = settings;
        this.instance = instance;
    }

    /** Asks a running sweep to stop after the scope that it is on, and refuses to start another. */
    public void requestStop() {
        stopping = true;
    }

    /** At startup: a sweep whose instance died is marked abandoned instead of waiting for its lease. */
    public int abandonStale() {
        int abandoned = sweeps.abandonExpired();
        if (abandoned > 0) {
            LOG.warn("{} sweep(s) of an earlier instance were abandoned", abandoned);
        }
        return abandoned;
    }

    /** One tick of the schedule. */
    public Result sweep(SweepPrincipal principal) {
        principal.require(SweepPrincipal.ROUTINE_RUN);
        if (stopping) {
            return Result.INTERRUPTED;
        }
        if (!admission.open()) {
            metrics.sweepSkipped("fenced");
            return Result.FENCED;
        }
        List<Scope> scopes = new ArrayList<>(configured.scopes());
        scopes.sort(Comparator.comparing((Scope scope) -> scope.tenantId().toString())
                .thenComparing(scope -> scope.bookId().toString()));
        if (scopes.isEmpty()) {
            metrics.sweepSkipped("no-scopes");
            return Result.NO_SCOPES;
        }
        String digest = Digests.sha256Hex(String.join(
                "\n",
                scopes.stream()
                        .map(scope -> scope.tenantId() + "." + scope.bookId())
                        .toList()));
        Optional<Sweep> started = sweeps.tryStart(instance, digest, scopes.size(), settings.lease());
        if (started.isEmpty()) {
            metrics.sweepSkipped("held-elsewhere");
            return Result.HELD_ELSEWHERE;
        }
        return execute(principal, started.get(), scopes);
    }

    private Result execute(SweepPrincipal principal, Sweep sweep, List<Scope> scopes) {
        long began = System.nanoTime();
        int covered = 0;
        boolean unfinished = false;
        boolean fenced = false;
        try {
            for (Scope scope : scopes) {
                if (stopping) {
                    unfinished = true;
                    break;
                }
                if (!sweeps.renew(sweep, settings.lease())) {
                    LOG.warn("Sweep {} was taken over by another instance; this one writes nothing more", sweep.id());
                    return Result.LOST;
                }
                Attempted attempted = attempt(sweep, principal, scope);
                if (attempted == null) {
                    LOG.warn("Sweep {} was taken over by another instance; this one writes nothing more", sweep.id());
                    return Result.LOST;
                }
                if (!sweeps.recordScope(
                        sweep,
                        scope,
                        attempted.attempts(),
                        attempted.outcome(),
                        attempted.runId(),
                        attempted.detail())) {
                    LOG.warn("Sweep {} no longer belongs to this instance", sweep.id());
                    return Result.LOST;
                }
                metrics.scopeFinished(attempted.outcome());
                if (attempted.outcome().producedRun()) {
                    covered++;
                }
                if (attempted.outcome() == SweepOutcome.FENCED) {
                    fenced = true;
                    break;
                }
            }
        } catch (RuntimeException failure) {
            // Whatever went wrong, the sweep must not stay running until its lease runs out when this instance can say
            // so.
            LOG.error("Sweep {} failed unexpectedly: {}", sweep.id(), failure.toString());
            sweeps.finish(sweep, SweepStatus.PARTIAL);
            metrics.sweepFinished(
                    SweepStatus.PARTIAL, Duration.ofNanos(System.nanoTime() - began), scopes.size() - covered);
            throw failure;
        }
        SweepStatus status;
        if (unfinished && !fenced) {
            status = SweepStatus.INTERRUPTED;
        } else if (covered == scopes.size()) {
            status = SweepStatus.COMPLETE;
        } else {
            status = SweepStatus.PARTIAL;
        }
        boolean finished = sweeps.finish(sweep, status);
        metrics.sweepFinished(status, Duration.ofNanos(System.nanoTime() - began), scopes.size() - covered);
        if (!finished) {
            return Result.LOST;
        }
        return switch (status) {
            case COMPLETE -> Result.COMPLETE;
            case INTERRUPTED -> Result.INTERRUPTED;
            default -> Result.PARTIAL;
        };
    }

    private record Attempted(SweepOutcome outcome, UUID runId, int attempts, String detail) {}

    /** The attempts of one scope: each with a time limit, a bounded number of them, and a pause that grows. */
    private Attempted attempt(Sweep sweep, SweepPrincipal principal, Scope scope) {
        String detail = null;
        SweepOutcome failure = SweepOutcome.ERROR;
        for (int attempt = 1; attempt <= settings.attempts(); attempt++) {
            if (!admission.open()) {
                return new Attempted(SweepOutcome.FENCED, null, attempt, "the fence is not open");
            }
            if (!sweeps.renew(sweep, settings.lease())) {
                return null;
            }
            Future<ReconciliationRun> running = executor.submit(() -> runs.run(scope, principal.name()));
            try {
                ReconciliationRun run = running.get(settings.scopeTimeout().toNanos(), TimeUnit.NANOSECONDS);
                return new Attempted(SweepOutcome.of(run.status()), run.runId(), attempt, null);
            } catch (TimeoutException late) {
                running.cancel(true);
                failure = SweepOutcome.TIMED_OUT;
                detail = "no answer within " + settings.scopeTimeout();
            } catch (ExecutionException failed) {
                failure = SweepOutcome.ERROR;
                detail = describe(failed.getCause());
            } catch (InterruptedException interrupted) {
                running.cancel(true);
                Thread.currentThread().interrupt();
                return new Attempted(SweepOutcome.ERROR, null, attempt, "interrupted");
            }
            if (attempt < settings.attempts()
                    && !stopping
                    && !pause(settings.backoff().multipliedBy(attempt))) {
                return new Attempted(failure, null, attempt, detail);
            }
            if (stopping) {
                return new Attempted(failure, null, attempt, detail);
            }
        }
        if (!admission.open()) {
            return new Attempted(SweepOutcome.FENCED, null, settings.attempts(), "the fence is not open");
        }
        return new Attempted(failure, null, settings.attempts(), detail);
    }

    private static boolean pause(Duration length) {
        try {
            Thread.sleep(length);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The class of the failure and its code if it has one. Never its message: messages may carry identifiers. */
    private static String describe(Throwable failure) {
        String text = failure == null ? "unknown" : failure.getClass().getSimpleName();
        if (failure instanceof com.ebenyra.common.domain.exceptions.Problem problem) {
            text = text + " " + problem.code();
        }
        return text.length() > 200 ? text.substring(0, 200) : text;
    }
}
