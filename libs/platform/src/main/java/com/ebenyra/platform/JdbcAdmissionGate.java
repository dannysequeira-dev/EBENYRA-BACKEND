package com.ebenyra.platform;

import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.FenceLease;
import com.ebenyra.platform.core.Problem;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Admission inside the transaction of the effect. It runs first and does three things:
 *
 * <ol>
 *   <li>It asks the monitor whether the verified lease allows the mode, which refuses without a valid
 *       lease or in a phase that does not allow it.
 *   <li>It reads the gate row {@code FOR SHARE}. A change of the gate takes the row exclusively, so it
 *       waits for every transaction that was admitted under the earlier state, and a transaction that
 *       starts after it sees the new one. The epoch of the row must equal that of the lease, an
 *       opening mode needs an open gate, and an open gate must carry the digest of the very approvals
 *       that the lease names.
 *   <li>It sets the admission of the transaction, which the triggers of every table check again, so
 *       that a path that skipped this step fails in the database. The value is
 *       {@code <epoch>:<mode>:<lease phase>}: the database admits a reassertion only when the lease
 *       itself is in the reassertion phase, not merely when the gate row is ready for it.
 * </ol>
 */
public final class JdbcAdmissionGate implements AdmissionGate {

    private record Gate(long epoch, String phase, String authorizationDigest) {}

    private final JdbcClient jdbc;
    private final FenceMonitor monitor;

    public JdbcAdmissionGate(JdbcClient jdbc, FenceMonitor monitor) {
        this.jdbc = jdbc;
        this.monitor = monitor;
    }

    @Override
    public void admit(AdmissionMode mode) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Admission happens inside the transaction of the effect");
        }
        FenceLease lease = monitor.admit(mode);
        Gate gate = jdbc.sql(
                        "SELECT epoch, phase, authorization_digest FROM recovery_gate WHERE singleton" + " FOR SHARE")
                .query((row, n) ->
                        new Gate(row.getLong("epoch"), row.getString("phase"), row.getString("authorization_digest")))
                .single();
        if (gate.epoch() != lease.epoch()) {
            throw unavailable("RECOVERY_EPOCH_MISMATCH", "The gate of this service is of another epoch");
        }
        boolean opening = mode == AdmissionMode.REGULAR || mode == AdmissionMode.INTAKE;
        if ((opening && !gate.phase().equals("OPEN"))
                || (mode == AdmissionMode.REASSERT && !gate.phase().equals("REASSERTING"))) {
            throw unavailable("RECOVERY_IN_PROGRESS", "The gate of this service is not open for this work");
        }
        String phase = lease.statement().phase();
        if (gate.phase().equals("OPEN") && (phase.equals("OPEN") || phase.equals("LEGACY"))) {
            String expected = phase.equals("OPEN") ? lease.statement().authorization() : null;
            if (!Objects.equals(gate.authorizationDigest(), expected)) {
                throw unavailable("RECOVERY_IN_PROGRESS", "The open gate does not carry the authorization");
            }
        }
        jdbc.sql("SELECT set_config('ebenyra.admission', :value, true)")
                .param(
                        "value",
                        lease.epoch() + ":" + mode.name() + ":"
                                + lease.statement().phase())
                .query(String.class)
                .single();
    }

    @Override
    public long currentEpoch() {
        return monitor.lease()
                .map(FenceLease::epoch)
                .orElseThrow(() -> unavailable("RECOVERY_FENCE_UNAVAILABLE", "No valid recovery lease is held"));
    }

    private Problem unavailable(String code, String message) {
        monitor.recordRefusal(code);
        return new Problem(ErrorKind.UNAVAILABLE, code, message, true);
    }
}
