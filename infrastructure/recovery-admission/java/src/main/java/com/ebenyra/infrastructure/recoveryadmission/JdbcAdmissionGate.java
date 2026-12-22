package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Admission inside the transaction of the effect. It does three things, in this order:
 *
 * <ol>
 *   <li>It reads the gate row {@code FOR SHARE}. This is the first statement of the transaction, so
 *       the server transaction, and with it {@code transaction_timeout}, starts here and not later. A
 *       change of the gate takes the row exclusively, so it waits for every transaction that holds
 *       this lock, and a transaction that starts after it sees the new state.
 *   <li>It asks the monitor whether the verified lease is still valid and allows the mode. Because
 *       this comes after the read, a lease that ran out while the read waited is refused, and a
 *       transaction that was admitted has started no earlier than the time at which the lease was
 *       valid. The control plane waits for the lease time plus the transaction timeout before it
 *       declares the services fenced, which therefore also covers the time before the first
 *       statement. The epoch of the row must equal that of the lease, an opening mode needs an open
 *       gate, and an open gate must carry the digest of the very approvals that the lease names.
 *   <li>It sets the admission of the transaction, which the triggers of every table check again, so
 *       that a path that skipped this step fails in the database. The value is
 *       {@code <epoch>:<mode>:<lease phase>}: the database admits a reassertion only when the lease
 *       itself is in the reassertion phase, not merely when the gate row is ready for it.
 * </ol>
 *
 * <p>It returns the {@link AdmittedContext} (epoch, incident, phase) of that very lease, so that a use case compares its
 * authorization with what the database was told and not with a later read of the monitor.
 */
public final class JdbcAdmissionGate implements AdmissionGate {

    record Gate(long epoch, String phase, String authorizationDigest) {}

    /** The reads and writes of admission, which a test replaces to control their order and timing. */
    interface Database {

        /** The first statement of the transaction: the gate row, locked {@code FOR SHARE}. */
        Gate readGateForShare();

        /** Sets the admission value that the triggers check, for this transaction only. */
        void setAdmission(String value);
    }

    private final Database database;
    private final FenceMonitor monitor;

    public JdbcAdmissionGate(JdbcClient jdbc, FenceMonitor monitor) {
        this(
                new Database() {
                    @Override
                    public Gate readGateForShare() {
                        return jdbc.sql("SELECT epoch, phase, authorization_digest FROM recovery_gate"
                                        + " WHERE singleton FOR SHARE")
                                .query((row, n) -> new Gate(
                                        row.getLong("epoch"),
                                        row.getString("phase"),
                                        row.getString("authorization_digest")))
                                .single();
                    }

                    @Override
                    public void setAdmission(String value) {
                        jdbc.sql("SELECT set_config('ebenyra.admission', :value, true)")
                                .param("value", value)
                                .query(String.class)
                                .single();
                    }
                },
                monitor);
    }

    JdbcAdmissionGate(Database database, FenceMonitor monitor) {
        this.database = database;
        this.monitor = monitor;
    }

    @Override
    public AdmittedContext admit(AdmissionMode mode) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Admission happens inside the transaction of the effect");
        }
        Gate gate = database.readGateForShare();
        FenceLease lease = monitor.admit(mode);
        if (gate.epoch() != lease.epoch()) {
            throw unavailable("RECOVERY_EPOCH_MISMATCH", "The gate of this service is of another epoch");
        }
        // The request may have passed its HTTP epoch check before this transaction could begin.
        // Compare against the very lease whose epoch matched the locked gate, not a second monitor read.
        if (!SenderEpoch.matches(lease.epoch())) {
            throw unavailable("RECOVERY_EPOCH_MISMATCH", "The sender is in another recovery epoch");
        }
        boolean opening = mode == AdmissionMode.REGULAR || mode == AdmissionMode.INTAKE;
        if ((opening && !gate.phase().equals("OPEN"))
                || ((mode == AdmissionMode.REASSERT || mode == AdmissionMode.RESOLVE)
                        && !gate.phase().equals("REASSERTING"))) {
            throw unavailable("RECOVERY_IN_PROGRESS", "The gate of this service is not open for this work");
        }
        String phase = lease.statement().phase();
        if (gate.phase().equals("OPEN") && (phase.equals("OPEN") || phase.equals("LEGACY"))) {
            String expected = phase.equals("OPEN") ? lease.statement().authorization() : null;
            if (!Objects.equals(gate.authorizationDigest(), expected)) {
                throw unavailable("RECOVERY_IN_PROGRESS", "The open gate does not carry the authorization");
            }
        }
        database.setAdmission(lease.epoch() + ":" + mode.name() + ":" + phase);
        // The context is built from the lease and the gate row that the checks above used: no second read.
        return new AdmittedContext(lease.epoch(), lease.statement().incident(), phase);
    }

    @Override
    public long currentEpoch() {
        return monitor.lease()
                .map(FenceLease::epoch)
                .orElseThrow(() -> unavailable("RECOVERY_FENCE_UNAVAILABLE", "No valid recovery lease is held"));
    }

    @Override
    public String currentIncident() {
        return monitor.lease()
                .map(lease -> lease.statement().incident())
                .orElseThrow(() -> unavailable("RECOVERY_FENCE_UNAVAILABLE", "No valid recovery lease is held"));
    }

    private Problem unavailable(String code, String message) {
        monitor.recordRefusal(code);
        return new Problem(ErrorKind.UNAVAILABLE, code, message, true);
    }
}
