package com.ebenyra.platform;

import com.ebenyra.platform.core.FenceLease;
import com.ebenyra.platform.core.LeaseStatement;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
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
 * A gate never goes back to an earlier epoch, and a restart does not clear it. Whatever the database
 * says, an open gate admits nothing without a lease that agrees.
 */
public final class FenceCoordinator implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(FenceCoordinator.class);

    private final FenceMonitor monitor;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final FenceProperties properties;
    private ScheduledExecutorService scheduler;

    public FenceCoordinator(
            FenceMonitor monitor, JdbcClient jdbc, PlatformTransactionManager manager, FenceProperties properties) {
        this.monitor = monitor;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        this.properties = properties;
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
            Desired desired = desired(lease.get().statement());
            if (differs(desired)) {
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

    private boolean differs(Desired desired) {
        return jdbc.sql("SELECT epoch < :epoch OR (epoch = :epoch AND (phase <> :phase"
                        + " OR authorization_digest IS DISTINCT FROM CAST(:digest AS char(64)))) FROM recovery_gate"
                        + " WHERE singleton")
                .param("epoch", desired.epoch())
                .param("phase", desired.phase())
                .param("digest", desired.digest())
                .query(Boolean.class)
                .single();
    }

    private void apply(Desired desired) {
        transaction.executeWithoutResult(status -> {
            int changed = jdbc.sql("""
                            UPDATE recovery_gate SET epoch = :epoch, phase = :phase,
                                authorization_digest = CAST(:digest AS char(64)), control_head = :head,
                                changed_at = now()
                            WHERE singleton AND (epoch < :epoch OR (epoch = :epoch AND (phase <> :phase
                                OR authorization_digest IS DISTINCT FROM CAST(:digest AS char(64)))))""")
                    .param("epoch", desired.epoch())
                    .param("phase", desired.phase())
                    .param("digest", desired.digest())
                    .param("head", desired.controlHead())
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

    /** Starts before the web server, so that a service is not ready before it has asked once. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 2;
    }
}
