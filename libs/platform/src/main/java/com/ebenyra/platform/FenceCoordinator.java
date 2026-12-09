package com.ebenyra.platform;

import com.ebenyra.platform.core.FenceLease;
import com.ebenyra.platform.core.LeaseStatement;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps the lease and the gate row of a service in step, outside any request. On every tick it asks
 * for a lease. When the lease asks for another gate it
 *
 * <ol>
 *   <li>removes the lease first, so that new admissions are refused at once;
 *   <li>changes the gate row and writes its event row in one transaction, which takes the row
 *       exclusively and so waits for every transaction that was admitted before;
 *   <li>asks again, so that the control plane sees the committed gate.
 * </ol>
 *
 * The JDBC client and the transaction manager belong to the pool of the gate role, which is not the runtime pool of the
 * service: only this class changes the gate, and the runtime role has no right to.
 *
 * <p>A gate never goes back to an earlier epoch or to an earlier control head, and a restart does not clear
 * it. A lease that states a head behind the gate is refused. Whatever the database
 * says, an open gate admits nothing without a lease that agrees.
 */
public final class FenceCoordinator implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(FenceCoordinator.class);

    private final FenceMonitor monitor;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final FenceProperties properties;
    private final BooleanSupplier separation;
    private boolean separated;
    private ScheduledExecutorService scheduler;

    public FenceCoordinator(
            FenceMonitor monitor, JdbcClient jdbc, PlatformTransactionManager manager, FenceProperties properties) {
        this(monitor, jdbc, manager, properties, () -> true);
    }

    /**
     * @param separation checks that the gate role is not the runtime role. It throws if it is, and answers false, or
     *     throws a {@link DataAccessException}, while the database cannot be asked. The gate is not moved until it
     *     has answered true.
     */
    public FenceCoordinator(
            FenceMonitor monitor,
            JdbcClient jdbc,
            PlatformTransactionManager manager,
            FenceProperties properties,
            BooleanSupplier separation) {
        this.monitor = monitor;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        this.properties = properties;
        this.separation = separation;
    }

    /** True once the gate role is known to be another role than the runtime role. */
    private boolean separated() {
        if (!separated) {
            separated = separation.getAsBoolean();
        }
        return separated;
    }

    private record Desired(long epoch, String phase, String digest, String controlHead) {}

    /** One round. It never throws: a failure leaves the service fenced by its lease. */
    public synchronized void tick() {
        try {
            monitor.refresh();
            Optional<FenceLease> lease = monitor.lease();
            if (lease.isEmpty()) {
                return;
            }
            if (!separated()) {
                return;
            }
            Desired desired = desired(lease.get().statement());
            Gate gate = gate();
            if (behind(desired, gate)) {
                // The control plane states an older state than this gate has already followed: it was
                // set back, or the lease is stale. The gate never goes back, so nothing is admitted.
                monitor.fence();
                LOG.error(
                        "The lease states control head {} behind the gate at {}; the service stays fenced",
                        desired.controlHead(),
                        gate.controlHead());
                return;
            }
            if (differs(desired, gate)) {
                monitor.fence();
                apply(desired);
                monitor.refresh();
            }
        } catch (RuntimeException e) {
            LOG.error("The fence round failed; the service stays fenced until it succeeds", e);
        }
    }

    private static Desired desired(LeaseStatement lease) {
        return switch (lease.phase()) {
            case "OPEN" -> new Desired(lease.epoch(), "OPEN", lease.authorization(), lease.controlHead());
            case "LEGACY" -> new Desired(lease.epoch(), "OPEN", null, lease.controlHead());
            // The control plane waits for every gate to be ready before it starts reassertion. The lease
            // itself still allows reasserting only in its own phase.
            case "RESTORING", "REASSERTING" -> new Desired(lease.epoch(), "REASSERTING", null, lease.controlHead());
            default -> new Desired(lease.epoch(), "FENCED", null, lease.controlHead());
        };
    }

    private record Gate(long epoch, String phase, String digest, String controlHead) {}

    private Gate gate() {
        return jdbc.sql("SELECT epoch, phase, authorization_digest, control_head FROM recovery_gate WHERE singleton")
                .query((row, n) -> new Gate(
                        row.getLong("epoch"),
                        row.getString("phase"),
                        row.getString("authorization_digest"),
                        row.getString("control_head")))
                .single();
    }

    /** The sequence of a control head, {@code <sequence>:<digest>}, or -1 if it has not that form. */
    static long sequence(String controlHead) {
        int colon = controlHead == null ? -1 : controlHead.indexOf(':');
        if (colon < 1 || colon > 18) {
            return -1;
        }
        try {
            return Long.parseLong(controlHead.substring(0, colon));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** A head that cannot be read, on either side, is never followed. */
    private static boolean behind(Desired desired, Gate gate) {
        long wanted = sequence(desired.controlHead());
        long held = sequence(gate.controlHead());
        return wanted < 0 || held < 0 || wanted < held;
    }

    private static boolean differs(Desired desired, Gate gate) {
        return gate.epoch() < desired.epoch()
                || (gate.epoch() == desired.epoch()
                        && (!gate.phase().equals(desired.phase())
                                || !Objects.equals(
                                        gate.digest() == null
                                                ? null
                                                : gate.digest().strip(),
                                        desired.digest())));
    }

    private void apply(Desired desired) {
        transaction.executeWithoutResult(status -> {
            int changed = jdbc.sql("""
                            UPDATE recovery_gate SET epoch = :epoch, phase = :phase,
                                authorization_digest = CAST(:digest AS char(64)), control_head = :head,
                                changed_at = now()
                            WHERE singleton AND (epoch < :epoch OR (epoch = :epoch AND (phase <> :phase
                                OR authorization_digest IS DISTINCT FROM CAST(:digest AS char(64)))))
                                AND split_part(control_head, ':', 1)::bigint <= :sequence""")
                    .param("epoch", desired.epoch())
                    .param("phase", desired.phase())
                    .param("digest", desired.digest())
                    .param("head", desired.controlHead())
                    .param("sequence", sequence(desired.controlHead()))
                    .update();
            if (changed == 1) {
                jdbc.sql("""
                                INSERT INTO recovery_gate_event (epoch, phase, authorization_digest, control_head)
                                VALUES (:epoch, :phase, CAST(:digest AS char(64)), :head)""")
                        .param("epoch", desired.epoch())
                        .param("phase", desired.phase())
                        .param("digest", desired.digest())
                        .param("head", desired.controlHead())
                        .update();
                LOG.warn("The recovery gate is now epoch {} {}", desired.epoch(), desired.phase());
            }
        });
    }

    @Override
    public synchronized void start() {
        try {
            separated();
        } catch (DataAccessException e) {
            LOG.error("The gate role could not be checked yet; the gate is not moved until it is", e);
        }
        tick();
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "fence-coordinator");
            thread.setDaemon(true);
            return thread;
        });
        long millis = properties.interval().toMillis();
        scheduler.scheduleWithFixedDelay(this::tick, millis, millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void stop() {
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return scheduler != null;
    }

    /**
     * Starts after the web server, whose own phase is lower. A request that arrives before the first
     * round holds no lease and is refused, which is the fail-closed answer. Readiness is published
     * only after every lifecycle bean has started, so an orchestrator sends traffic after the first
     * round has asked once.
     */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 2;
    }
}
