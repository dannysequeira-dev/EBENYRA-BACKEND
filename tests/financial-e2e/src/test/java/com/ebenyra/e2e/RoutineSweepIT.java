package com.ebenyra.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.adapter.in.schedule.RoutineSweepScheduler;
import com.ebenyra.reconciliation.adapter.out.persistence.JdbcSweeps;
import com.ebenyra.reconciliation.domain.Sweep;
import com.ebenyra.reconciliation.domain.SweepOutcome;
import com.ebenyra.reconciliation.domain.SweepStatus;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.AbstractDataSource;

/**
 * Scheduled routine reconciliation against the real PostgreSQL roles and the real services. What it proves: one sweep
 * runs at a time whoever starts it, a lease that expired is taken over and its stale holder can write nothing more, the
 * database refuses what the store would never do, the schedule runs the ordinary reconciliation of the listed scope and
 * never a recovery run, a fenced service runs no sweep, an instance that starts abandons an expired sweep, and a
 * schedule that is off or lists no scope starts nothing. What it does not prove: behaviour under load, several instances
 * of the service in several processes, or that a routine run notices a restore that nobody declared.
 */
class RoutineSweepIT {

    private static final String SERVICE = "reconciliation";
    private static final String OWNER = "reconciliation_owner";
    private static final String APP = "reconciliation_app";

    private static Kernel kernel;
    private static ConfigurableApplicationContext reconciliation;
    private static JdbcSweeps store;

    @BeforeAll
    static void start() throws Exception {
        Databases.fresh(SERVICE);
        kernel = new Kernel();
        reconciliation = kernel.startReconciliation();
        // The store as the service uses it: the runtime role, one statement at a time.
        DataSource runtime = new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                return Kernel.connect(SERVICE, APP);
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                return getConnection();
            }
        };
        store = new JdbcSweeps(JdbcClient.create(runtime));
    }

    @AfterAll
    static void stop() {
        reconciliation.close();
        kernel.close();
    }

    private static String digest(int seed) {
        return String.format("%064x", seed);
    }

    private static void eventually(String what, int seconds, BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(seconds);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("timed out waiting for " + what).isBefore(deadline);
            Thread.sleep(250);
        }
    }

    private static void asOwner(String sql) {
        try (Connection connection = Kernel.connect(SERVICE, OWNER);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void asApp(String sql) {
        try (Connection connection = Kernel.connect(SERVICE, APP);
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Ends whatever sweep is running, so that every test starts from no running sweep. */
    private static void endRunningSweeps() {
        asApp("UPDATE reconciliation_sweep SET status = 'INTERRUPTED', finished_at = now() WHERE status = 'RUNNING'");
    }

    private static String status(UUID sweep) {
        return Databases.value(SERVICE, "SELECT status FROM reconciliation_sweep WHERE id = ?", sweep);
    }

    @Test
    void oneSweepRunsAtATimeWhoeverStartsIt() throws Exception {
        endRunningSweeps();
        List<CompletableFuture<Optional<Sweep>>> starts = new ArrayList<>();
        for (int instance = 0; instance < 8; instance++) {
            String name = "instance-" + instance;
            starts.add(CompletableFuture.supplyAsync(() -> store.tryStart(name, digest(1), 1, Duration.ofMinutes(5))));
        }
        List<Sweep> won = starts.stream()
                .map(CompletableFuture::join)
                .flatMap(Optional::stream)
                .toList();

        assertThat(won)
                .as("exactly one of eight concurrent instances holds the sweep")
                .hasSize(1);
        assertThat(store.tryStart("late", digest(1), 1, Duration.ofMinutes(5))).isEmpty();
        assertThat(Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_sweep WHERE status = 'RUNNING'"))
                .isEqualTo("1");

        assertThat(store.finish(won.getFirst(), SweepStatus.COMPLETE)).isTrue();
        assertThat(store.tryStart("after", digest(1), 1, Duration.ofMinutes(5))).isPresent();
        endRunningSweeps();
    }

    @Test
    void anExpiredLeaseIsTakenOverAndItsStaleHolderCanWriteNothingMore() throws Exception {
        endRunningSweeps();
        Sweep stale =
                store.tryStart("slow", digest(2), 1, Duration.ofSeconds(1)).orElseThrow();
        Thread.sleep(1_500);

        Sweep taken =
                store.tryStart("fast", digest(2), 1, Duration.ofMinutes(5)).orElseThrow();

        assertThat(status(stale.id())).isEqualTo("ABANDONED");
        assertThat(taken.sequence()).isGreaterThan(stale.sequence());
        // The fencing sequence: the holder that lost the sweep writes nothing, and says so.
        Scope scope = new Scope(kernel.tenant, kernel.book);
        assertThat(store.renew(stale, Duration.ofMinutes(5))).isFalse();
        assertThat(store.recordScope(stale, scope, 1, SweepOutcome.ERROR, null, "late"))
                .isFalse();
        assertThat(store.finish(stale, SweepStatus.COMPLETE)).isFalse();
        assertThat(status(stale.id())).isEqualTo("ABANDONED");
        assertThat(store.renew(taken, Duration.ofMinutes(5))).isTrue();
        assertThat(store.recordScope(taken, scope, 1, SweepOutcome.ERROR, null, "recorded"))
                .isTrue();
        assertThat(store.finish(taken, SweepStatus.PARTIAL)).isTrue();
        endRunningSweeps();
    }

    @Test
    void theDatabaseRefusesWhatTheStoreWouldNeverDo() {
        endRunningSweeps();
        Sweep sweep =
                store.tryStart("guarded", digest(3), 1, Duration.ofMinutes(5)).orElseThrow();
        Scope scope = new Scope(kernel.tenant, kernel.book);
        assertThat(store.recordScope(sweep, scope, 1, SweepOutcome.ERROR, null, "once"))
                .isTrue();
        // One outcome per scope per sweep.
        assertThatThrownBy(() -> store.recordScope(sweep, scope, 2, SweepOutcome.ERROR, null, "twice"))
                .isInstanceOf(RuntimeException.class);
        // The runtime role changes only the status, the lease and the finish time of a sweep.
        assertThatThrownBy(() -> asApp("UPDATE reconciliation_sweep SET owner_instance = 'someone else' WHERE id = '"
                        + sweep.id() + "'"))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> asApp("DELETE FROM reconciliation_sweep WHERE id = '" + sweep.id() + "'"))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> asApp("TRUNCATE reconciliation_sweep_scope"))
                .hasMessageContaining("permission denied");
        assertThatThrownBy(() -> asApp("UPDATE reconciliation_sweep_scope SET outcome = 'PASSED'"))
                .hasMessageContaining("permission denied");
        // The owner cannot rewrite history either: the triggers refuse.
        assertThatThrownBy(() -> asOwner("DELETE FROM reconciliation_sweep WHERE id = '" + sweep.id() + "'"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> asOwner("UPDATE reconciliation_sweep_scope SET detail = 'changed'"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> asOwner("TRUNCATE reconciliation_sweep_scope")).hasMessageContaining("append-only");
        assertThatThrownBy(() ->
                        asOwner("UPDATE reconciliation_sweep SET scope_count = 2 WHERE id = '" + sweep.id() + "'"))
                .hasMessageContaining("append-only");
        // An outcome that says a run ended names the run, and one that says none did names none.
        assertThatThrownBy(() -> asOwner("INSERT INTO reconciliation_sweep_scope (sweep_id, sweep_sequence, tenant_id,"
                        + " book_id, attempts, outcome) VALUES ('" + sweep.id() + "', " + sweep.sequence()
                        + ", gen_random_uuid(), gen_random_uuid(), 1, 'PASSED')"))
                .hasMessageContaining("violates check constraint");
        // An outcome of another sequence than the one the sweep holds is refused by the trigger.
        assertThatThrownBy(() -> asOwner("INSERT INTO reconciliation_sweep_scope (sweep_id, sweep_sequence, tenant_id,"
                        + " book_id, attempts, outcome) VALUES ('" + sweep.id() + "', " + (sweep.sequence() + 1000)
                        + ", gen_random_uuid(), gen_random_uuid(), 1, 'ERROR')"))
                .hasMessageContaining("holder of a running sweep");
        assertThat(store.finish(sweep, SweepStatus.COMPLETE)).isTrue();
        // A finished sweep never changes again, and takes no more outcomes.
        assertThatThrownBy(() -> asApp("UPDATE reconciliation_sweep SET status = 'RUNNING', finished_at = NULL"
                        + " WHERE id = '" + sweep.id() + "'"))
                .hasMessageContaining("append-only");
        assertThat(store.recordScope(
                        sweep, new Scope(UUID.randomUUID(), UUID.randomUUID()), 1, SweepOutcome.ERROR, null, "x"))
                .isFalse();
    }

    @Test
    void theScheduleRunsTheListedScopeAsRoutineReconciliationAndNeverARecoveryRun() throws Exception {
        endRunningSweeps();
        long before = Long.parseLong(Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_sweep"));
        ConfigurableApplicationContext scheduled = kernel.startReconciliation(
                "--ebenyra.reconciliation.schedule.enabled=true",
                "--ebenyra.reconciliation.schedule.principal=drill-schedule",
                "--ebenyra.reconciliation.schedule.scopes[0].tenant-id=" + kernel.tenant,
                "--ebenyra.reconciliation.schedule.scopes[0].book-id=" + kernel.book,
                "--ebenyra.reconciliation.schedule.initial-delay=0s",
                "--ebenyra.reconciliation.schedule.interval=1s",
                "--ebenyra.reconciliation.schedule.shutdown-grace=10s");
        try {
            eventually(
                    "a sweep completes",
                    120,
                    () -> Long.parseLong(Databases.value(
                                    SERVICE,
                                    "SELECT count(*) FROM reconciliation_sweep WHERE status = 'COMPLETE' AND owner_instance"
                                            + " LIKE 'drill-schedule/%'"))
                            >= 1);

            String row = Databases.rows(
                            SERVICE,
                            "SELECT s.scope_count, c.outcome, r.mode, r.requested_by, r.recovery_epoch IS NULL"
                                    + " FROM reconciliation_sweep s JOIN reconciliation_sweep_scope c ON c.sweep_id = s.id"
                                    + " JOIN reconciliation_run r ON r.id = c.run_id"
                                    + " WHERE s.status = 'COMPLETE' AND s.owner_instance LIKE 'drill-schedule/%'"
                                    + " ORDER BY s.sequence LIMIT 1")
                    .getFirst();
            String[] columns = row.split("\\|");
            assertThat(columns[0]).isEqualTo("1");
            assertThat(columns[1]).isIn("PASSED", "DISCREPANCIES", "INCONCLUSIVE", "RUN_FAILED");
            assertThat(columns[2]).isEqualTo("ROUTINE");
            assertThat(columns[3]).isEqualTo("drill-schedule");
            assertThat(columns[4]).isEqualTo("t");
            // No run of a recovery was started, and no ticket or evidence was asked for by a schedule.
            assertThat(Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_run WHERE mode = 'RECOVERY'"))
                    .isEqualTo("0");
        } finally {
            scheduled.close();
        }
        // Stopping lets no sweep stay running.
        assertThat(Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_sweep WHERE status = 'RUNNING'"))
                .isEqualTo("0");
        assertThat(Long.parseLong(Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_sweep")))
                .isGreaterThan(before);
    }

    @Test
    void aFencedServiceRunsNoSweepAndTheScheduleResumesWhenItOpens() throws Exception {
        endRunningSweeps();
        TestControlPlane control = TestControlPlane.shared();
        ConfigurableApplicationContext scheduled = kernel.startReconciliation(
                "--ebenyra.reconciliation.schedule.enabled=true",
                "--ebenyra.reconciliation.schedule.principal=fenced-schedule",
                "--ebenyra.reconciliation.schedule.scopes[0].tenant-id=" + kernel.tenant,
                "--ebenyra.reconciliation.schedule.scopes[0].book-id=" + kernel.book,
                "--ebenyra.reconciliation.schedule.initial-delay=0s",
                "--ebenyra.reconciliation.schedule.interval=1s");
        try {
            String owned = "SELECT count(*) FROM reconciliation_sweep WHERE owner_instance LIKE 'fenced-schedule/%'";
            eventually("a first sweep", 120, () -> Long.parseLong(Databases.value(SERVICE, owned)) >= 1);

            control.incident();
            eventually(
                    "the gate of the service is fenced",
                    60,
                    () -> Databases.value(SERVICE, "SELECT phase FROM recovery_gate")
                            .equals("FENCED"));
            // A sweep that was already running when the fence closed ends; then nothing new starts.
            eventually(
                    "no sweep is running",
                    60,
                    () -> Databases.value(SERVICE, "SELECT count(*) FROM reconciliation_sweep WHERE status = 'RUNNING'")
                            .equals("0"));
            long whileFenced = Long.parseLong(Databases.value(SERVICE, owned));
            Thread.sleep(4_000);
            assertThat(Long.parseLong(Databases.value(SERVICE, owned)))
                    .as("a fenced service starts no sweep")
                    .isEqualTo(whileFenced);
        } finally {
            control.reopen();
            for (String service : RealControlPlane.FINANCIAL) {
                eventually(
                        "the gate of " + service + " opens",
                        120,
                        () -> Databases.value(service, "SELECT phase FROM recovery_gate")
                                .equals("OPEN"));
            }
        }
        try {
            long resumed = Long.parseLong(Databases.value(
                    SERVICE,
                    "SELECT count(*) FROM reconciliation_sweep WHERE owner_instance LIKE 'fenced-schedule/%'"));
            eventually(
                    "the schedule resumes",
                    120,
                    () -> Long.parseLong(
                                    Databases.value(
                                            SERVICE,
                                            "SELECT count(*) FROM reconciliation_sweep WHERE owner_instance LIKE 'fenced-schedule/%'"))
                            > resumed);
        } finally {
            scheduled.close();
        }
    }

    @Test
    void anInstanceThatStartsAbandonsASweepWhoseLeaseExpired() throws Exception {
        endRunningSweeps();
        UUID dead = UUID.randomUUID();
        asOwner("INSERT INTO reconciliation_sweep (id, status, owner_instance, scopes_digest, scope_count,"
                + " lease_expires_at) VALUES ('" + dead + "', 'RUNNING', 'crashed-instance', '" + digest(4)
                + "', 1, now() - interval '1 minute')");

        ConfigurableApplicationContext scheduled = kernel.startReconciliation(
                "--ebenyra.reconciliation.schedule.enabled=true",
                "--ebenyra.reconciliation.schedule.scopes[0].tenant-id=" + kernel.tenant,
                "--ebenyra.reconciliation.schedule.scopes[0].book-id=" + kernel.book,
                "--ebenyra.reconciliation.schedule.initial-delay=1h");
        try {
            assertThat(status(dead)).isEqualTo("ABANDONED");
        } finally {
            scheduled.close();
        }
    }

    @Test
    void aScheduleThatIsOffStartsNothingAndOneThatIsOnWithNoScopesDoesNotStart() {
        assertThat(reconciliation.getBeansOfType(RoutineSweepScheduler.class)).isEmpty();
        assertThatThrownBy(() -> kernel.startReconciliation("--ebenyra.reconciliation.schedule.enabled=true"))
                .hasStackTraceContaining("needs the scopes to run");
    }
}
