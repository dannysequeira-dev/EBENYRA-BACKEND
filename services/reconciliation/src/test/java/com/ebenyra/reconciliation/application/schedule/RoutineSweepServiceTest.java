package com.ebenyra.reconciliation.application.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.SweepAdmission;
import com.ebenyra.reconciliation.application.port.SweepMetrics;
import com.ebenyra.reconciliation.application.port.SweepScopes;
import com.ebenyra.reconciliation.application.port.Sweeps;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import com.ebenyra.reconciliation.domain.RunStatus;
import com.ebenyra.reconciliation.domain.Sweep;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepPrincipal;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The use case of the schedule, against an in-memory store that keeps the two rules of the real one: one running sweep
 * at a time, and only the holder of a sweep writes to it. The real store is proved against PostgreSQL in
 * {@code RoutineSweepIT}.
 */
class RoutineSweepServiceTest {

    private static final Scope ONE = new Scope(new UUID(0, 1), new UUID(0, 1));
    private static final Scope TWO = new Scope(new UUID(0, 2), new UUID(0, 1));
    private static final Scope THREE = new Scope(new UUID(0, 3), new UUID(0, 1));
    private static final SweepPrincipal SCHEDULE = new SweepPrincipal("schedule", Set.of(SweepPrincipal.ROUTINE_RUN));

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Store store = new Store();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final Recorded metrics = new Recorded();
    private final List<String> requestedBy = new ArrayList<>();

    @AfterEach
    void stop() {
        executor.shutdownNow();
    }

    /** Keeps what the real store keeps: one running sweep, a fencing sequence, and outcomes of the holder only. */
    private static final class Store implements Sweeps {
        final List<Sweep> sweeps = new ArrayList<>();
        final List<SweepStatus> statuses = new ArrayList<>();
        final List<String> outcomes = new ArrayList<>();
        final AtomicInteger renewals = new AtomicInteger();
        final AtomicInteger abandoned = new AtomicInteger();
        volatile boolean leaseTaken;

        @Override
        public synchronized int abandonExpired() {
            abandoned.incrementAndGet();
            return 0;
        }

        @Override
        public synchronized Optional<Sweep> tryStart(String owner, String digest, int count, Duration lease) {
            if (statuses.contains(SweepStatus.RUNNING)) {
                return Optional.empty();
            }
            Sweep sweep = new Sweep(UUID.randomUUID(), sweeps.size() + 1L, owner, digest, count);
            sweeps.add(sweep);
            statuses.add(SweepStatus.RUNNING);
            return Optional.of(sweep);
        }

        @Override
        public boolean renew(Sweep sweep, Duration lease) {
            renewals.incrementAndGet();
            return !leaseTaken;
        }

        @Override
        public synchronized boolean recordScope(
                Sweep sweep, Scope scope, int attempts, SweepOutcome outcome, UUID runId, String detail) {
            if (leaseTaken) {
                return false;
            }
            assertThat(runId != null)
                    .as("a run is named exactly when one ended")
                    .isEqualTo(outcome.producedRun());
            outcomes.add(scope.tenantId().getLeastSignificantBits() + ":" + outcome + ":" + attempts);
            return true;
        }

        @Override
        public synchronized boolean finish(Sweep sweep, SweepStatus status) {
            if (leaseTaken) {
                return false;
            }
            statuses.set(sweeps.indexOf(sweep), status);
            return true;
        }
    }

    private static final class Recorded implements SweepMetrics {
        final List<String> events = new ArrayList<>();

        @Override
        public synchronized void sweepFinished(SweepStatus status, Duration took, int uncoveredScopes) {
            events.add("sweep:" + status + ":uncovered=" + uncoveredScopes);
        }

        @Override
        public synchronized void scopeFinished(SweepOutcome outcome) {
            events.add("scope:" + outcome);
        }

        @Override
        public synchronized void sweepSkipped(String reason) {
            events.add("skipped:" + reason);
        }
    }

    private static ReconciliationRun ran(RunStatus status) {
        return new ReconciliationRun(UUID.randomUUID(), status, 1, 1, 0, 0, 0, 0, Instant.now(), Instant.now());
    }

    private RoutineSweepService service(
            RoutineSweepService.Runs runs, Duration scopeTimeout, int attempts, Scope... scopes) {
        SweepScopes listed = () -> List.of(scopes);
        SweepAdmission admission = open::get;
        return new RoutineSweepService(
                store,
                listed,
                admission,
                metrics,
                (scope, by) -> {
                    requestedBy.add(by);
                    return runs.run(scope, by);
                },
                executor,
                new RoutineSweepService.Settings(
                        scopeTimeout, attempts, Duration.ZERO, scopeTimeout.multipliedBy(attempts + 1L)),
                "instance-a");
    }

    private RoutineSweepService service(RoutineSweepService.Runs runs, Scope... scopes) {
        return service(runs, Duration.ofSeconds(5), 3, scopes);
    }

    @Test
    void everyListedScopeIsRunAsTheScheduleAndAWholeSweepIsComplete() {
        RoutineSweepService service = service(
                (scope, by) -> ran(scope.equals(TWO) ? RunStatus.DISCREPANCIES : RunStatus.PASSED), THREE, ONE, TWO);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.COMPLETE);

        // Whatever a run finds, the scope is covered: coverage is not health.
        assertThat(store.outcomes).containsExactly("1:PASSED:1", "2:DISCREPANCIES:1", "3:PASSED:1");
        assertThat(store.statuses).containsExactly(SweepStatus.COMPLETE);
        assertThat(requestedBy).containsOnly("schedule");
        assertThat(store.renewals.get())
                .as("before each scope and each attempt")
                .isEqualTo(6);
        assertThat(metrics.events).contains("sweep:COMPLETE:uncovered=0");
    }

    @Test
    void theScopesDigestDoesNotDependOnTheOrderTheyAreListedIn() {
        service((scope, by) -> ran(RunStatus.PASSED), ONE, TWO, THREE).sweep(SCHEDULE);
        service((scope, by) -> ran(RunStatus.PASSED), THREE, TWO, ONE).sweep(SCHEDULE);

        assertThat(store.sweeps).hasSize(2);
        assertThat(store.sweeps.get(0).scopesDigest())
                .isEqualTo(store.sweeps.get(1).scopesDigest());
        assertThat(store.sweeps.get(0).scopeCount()).isEqualTo(3);
    }

    @Test
    void aCallerWithoutThePermissionIsRefusedAndNothingStarts() {
        RoutineSweepService service = service((scope, by) -> ran(RunStatus.PASSED), ONE);

        assertThatThrownBy(() -> service.sweep(new SweepPrincipal("nobody", Set.of())))
                .isInstanceOf(Problem.class);

        assertThat(store.sweeps).isEmpty();
        assertThat(requestedBy).isEmpty();
    }

    @Test
    void aScheduleCanBeGivenNoPermissionButTheRoutineRun() {
        assertThatThrownBy(() -> new SweepPrincipal("schedule", Set.of("reconciliation:run")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SweepPrincipal("schedule", Set.of(SweepPrincipal.ROUTINE_RUN, "recovery:operate")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SweepPrincipal(" ", Set.of())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aFenceThatIsNotOpenStartsNothing() {
        open.set(false);
        RoutineSweepService service = service((scope, by) -> ran(RunStatus.PASSED), ONE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.FENCED);

        assertThat(store.sweeps).isEmpty();
        assertThat(requestedBy).isEmpty();
        assertThat(metrics.events).containsExactly("skipped:fenced");
    }

    @Test
    void aSweepThatAnotherInstanceHoldsIsNotStartedASecondTime() {
        store.tryStart("instance-b", "0".repeat(64), 1, Duration.ofMinutes(1));
        RoutineSweepService service = service((scope, by) -> ran(RunStatus.PASSED), ONE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.HELD_ELSEWHERE);

        assertThat(requestedBy).isEmpty();
        assertThat(store.sweeps).hasSize(1);
        assertThat(metrics.events).containsExactly("skipped:held-elsewhere");
    }

    @Test
    void noScopesMeansNoSweepAndNoAssumption() {
        RoutineSweepService service = service((scope, by) -> ran(RunStatus.PASSED));

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.NO_SCOPES);

        assertThat(store.sweeps).isEmpty();
    }

    @Test
    void aScopeThatKeepsFailingGetsItsBoundedAttemptsThenIsAnErrorAndTheSweepIsPartial() {
        AtomicInteger calls = new AtomicInteger();
        RoutineSweepService service = service(
                (scope, by) -> {
                    if (scope.equals(ONE)) {
                        calls.incrementAndGet();
                        throw new IllegalStateException("the owner is down");
                    }
                    return ran(RunStatus.PASSED);
                },
                Duration.ofSeconds(5),
                3,
                ONE,
                TWO);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.PARTIAL);

        assertThat(calls.get()).isEqualTo(3);
        assertThat(store.outcomes).containsExactly("1:ERROR:3", "2:PASSED:1");
        assertThat(store.statuses).containsExactly(SweepStatus.PARTIAL);
        assertThat(metrics.events).contains("sweep:PARTIAL:uncovered=1");
    }

    @Test
    void aFailureThatPassesIsRetriedAndRecordedWithItsAttempts() {
        AtomicInteger calls = new AtomicInteger();
        RoutineSweepService service = service(
                (scope, by) -> {
                    if (calls.incrementAndGet() == 1) {
                        throw new IllegalStateException("one bad moment");
                    }
                    return ran(RunStatus.PASSED);
                },
                ONE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.COMPLETE);

        assertThat(store.outcomes).containsExactly("1:PASSED:2");
    }

    @Test
    void aRunThatEndsFailedIsADurableRunAndCoversTheScope() {
        RoutineSweepService service = service((scope, by) -> ran(RunStatus.FAILED), ONE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.COMPLETE);

        assertThat(store.outcomes).containsExactly("1:RUN_FAILED:1");
    }

    @Test
    void aScopeThatTakesTooLongIsCancelledAndRecordedAsTimedOut() throws InterruptedException {
        AtomicBoolean cancelled = new AtomicBoolean();
        RoutineSweepService service = service(
                (scope, by) -> {
                    try {
                        Thread.sleep(Duration.ofSeconds(30));
                    } catch (InterruptedException interrupted) {
                        cancelled.set(true);
                        Thread.currentThread().interrupt();
                    }
                    return ran(RunStatus.PASSED);
                },
                Duration.ofMillis(100),
                1,
                ONE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.PARTIAL);

        assertThat(store.outcomes).containsExactly("1:TIMED_OUT:1");
        // Cancelling interrupts the run; the use case does not wait for it.
        Instant deadline = Instant.now().plusSeconds(5);
        while (!cancelled.get() && Instant.now().isBefore(deadline)) {
            Thread.sleep(20);
        }
        assertThat(cancelled).isTrue();
    }

    @Test
    void theFenceClosingInTheMiddleStopsTheSweepAndRecordsWhereItStopped() {
        RoutineSweepService service = service(
                (scope, by) -> {
                    open.set(false);
                    return ran(RunStatus.PASSED);
                },
                ONE,
                TWO,
                THREE);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.PARTIAL);

        // The first scope ended its run. The second found the fence closed before it started, and the third was never
        // reached: nothing is forced and nothing is claimed.
        assertThat(store.outcomes).containsExactly("1:PASSED:1", "2:FENCED:1");
        assertThat(store.statuses).containsExactly(SweepStatus.PARTIAL);
        assertThat(metrics.events).contains("sweep:PARTIAL:uncovered=2");
    }

    @Test
    void aStopRequestFinishesTheScopeItIsOnAndMarksTheSweepInterrupted() {
        AtomicReference<RoutineSweepService> self = new AtomicReference<>();
        RoutineSweepService service = service(
                (scope, by) -> {
                    self.get().requestStop();
                    return ran(RunStatus.PASSED);
                },
                ONE,
                TWO);
        self.set(service);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.INTERRUPTED);

        assertThat(store.outcomes).containsExactly("1:PASSED:1");
        assertThat(store.statuses).containsExactly(SweepStatus.INTERRUPTED);
        // A stopped service starts no new sweep.
        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.INTERRUPTED);
        assertThat(store.sweeps).hasSize(1);
    }

    @Test
    void aSweepWhoseLeaseAnotherInstanceTookWritesNothingMore() {
        RoutineSweepService service = service(
                (scope, by) -> {
                    store.leaseTaken = true;
                    return ran(RunStatus.PASSED);
                },
                ONE,
                TWO);

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.LOST);

        assertThat(store.outcomes).isEmpty();
        assertThat(store.statuses).containsExactly(SweepStatus.RUNNING);
        assertThat(requestedBy).hasSize(1);
    }

    @Test
    void anUnexpectedFailureFinishesTheSweepInsteadOfLeavingItRunning() {
        Sweeps broken = new Sweeps() {
            @Override
            public int abandonExpired() {
                return 0;
            }

            @Override
            public Optional<Sweep> tryStart(String owner, String digest, int count, Duration lease) {
                return store.tryStart(owner, digest, count, lease);
            }

            @Override
            public boolean renew(Sweep sweep, Duration lease) {
                return store.renew(sweep, lease);
            }

            @Override
            public boolean recordScope(
                    Sweep sweep, Scope scope, int attempts, SweepOutcome outcome, UUID run, String detail) {
                throw new IllegalStateException("the database went away");
            }

            @Override
            public boolean finish(Sweep sweep, SweepStatus status) {
                return store.finish(sweep, status);
            }
        };
        RoutineSweepService service = new RoutineSweepService(
                broken,
                () -> List.of(ONE),
                open::get,
                metrics,
                (scope, by) -> ran(RunStatus.PASSED),
                executor,
                new RoutineSweepService.Settings(Duration.ofSeconds(1), 1, Duration.ZERO, Duration.ofSeconds(2)),
                "instance-a");

        assertThatThrownBy(() -> service.sweep(SCHEDULE)).isInstanceOf(IllegalStateException.class);

        assertThat(store.statuses).containsExactly(SweepStatus.PARTIAL);
    }

    @Test
    void startingAbandonsWhatAnEarlierInstanceLeft() {
        service((scope, by) -> ran(RunStatus.PASSED), ONE).abandonStale();

        assertThat(store.abandoned.get()).isEqualTo(1);
    }

    @Test
    void aLeaseThatEndsBeforeTheAttemptsCouldEndIsRefusedAtStart() {
        // Three attempts of five minutes and their pauses do not fit in a lease of twelve minutes.
        assertThatThrownBy(() -> new RoutineSweepService.Settings(
                        Duration.ofMinutes(5),
                        3,
                        Duration.ofSeconds(5),
                        Duration.ofMinutes(5).plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(new RoutineSweepService.Settings(
                        Duration.ofMinutes(5), 3, Duration.ofSeconds(5), Duration.ofMinutes(25)))
                .isNotNull();
    }

    @Test
    void aLeaseTakenDuringARetryStopsTheSweepBeforeAnotherAttemptRuns() {
        AtomicInteger renewals = new AtomicInteger();
        Sweeps losing = new Sweeps() {
            @Override
            public int abandonExpired() {
                return 0;
            }

            @Override
            public Optional<Sweep> tryStart(String owner, String digest, int count, Duration lease) {
                return store.tryStart(owner, digest, count, lease);
            }

            @Override
            public boolean renew(Sweep sweep, Duration lease) {
                return renewals.incrementAndGet() < 2;
            }

            @Override
            public boolean recordScope(
                    Sweep sweep, Scope scope, int attempts, SweepOutcome outcome, UUID run, String detail) {
                return store.recordScope(sweep, scope, attempts, outcome, run, detail);
            }

            @Override
            public boolean finish(Sweep sweep, SweepStatus status) {
                return store.finish(sweep, status);
            }
        };
        AtomicInteger calls = new AtomicInteger();
        RoutineSweepService service = new RoutineSweepService(
                losing,
                () -> List.of(ONE),
                open::get,
                metrics,
                (scope, by) -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("fails");
                },
                executor,
                new RoutineSweepService.Settings(Duration.ofSeconds(1), 3, Duration.ZERO, Duration.ofSeconds(10)),
                "instance-a");

        assertThat(service.sweep(SCHEDULE)).isEqualTo(RoutineSweepService.Result.LOST);
        // The first renewal (before the scope) and the first attempt's renewal pass; the retry's renewal is refused.
        assertThat(calls.get()).isLessThan(3);
    }

    @Test
    void theSettingsBoundTheWorkTheScheduleMayDo() {
        assertThatThrownBy(
                        () -> new RoutineSweepService.Settings(Duration.ZERO, 3, Duration.ZERO, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RoutineSweepService.Settings(
                        Duration.ofSeconds(1), 11, Duration.ZERO, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RoutineSweepService.Settings(
                        Duration.ofSeconds(10), 3, Duration.ZERO, Duration.ofSeconds(10)))
                .as("a lease shorter than twice a scope would let another instance take over a live sweep")
                .isInstanceOf(IllegalStateException.class);
    }
}
