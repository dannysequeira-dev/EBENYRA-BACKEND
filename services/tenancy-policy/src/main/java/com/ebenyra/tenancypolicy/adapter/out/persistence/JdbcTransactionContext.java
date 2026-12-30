package com.ebenyra.tenancypolicy.adapter.out.persistence;

import com.ebenyra.tenancypolicy.application.port.TransactionContext;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** The tenant of a transaction, for row-level security, is a setting that ends with the transaction. */
@Repository
public class JdbcTransactionContext implements TransactionContext {

    private final JdbcClient jdbc;

    public JdbcTransactionContext(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void tenant(UUID tenantId) {
        scope(tenantId.toString());
    }

    @Override
    public void platform() {
        scope("platform");
    }

    private void scope(String value) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A tenant is named inside a transaction");
        }
        jdbc.sql("SELECT set_config('ebenyra.tenant', :value, true)")
                .param("value", value)
                .query(String.class)
                .single();
    }

    @Override
    public void allowWholeStateRewrite() {
        // The timer is armed when the transaction starts: it is disarmed, then armed again with the longer bound.
        local("transaction_timeout", "0");
        local("transaction_timeout", "120s");
    }

    @Override
    public void waitForProtection() {
        local("lock_timeout", "4500ms");
    }

    private void local(String setting, String value) {
        jdbc.sql("SELECT set_config(:setting, :value, true)")
                .param("setting", setting)
                .param("value", value)
                .query(String.class)
                .single();
    }

    @Override
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp() AS now")
                .query((row, n) -> Sql.instant(row, "now"))
                .single();
    }

    @Override
    public Epochs epochs() {
        return epochs("SELECT epoch FROM security_epoch WHERE id = 1");
    }

    @Override
    public Epochs lockEpochs() {
        // The stored epoch first, on its own: the lock is taken before anything else is read.
        jdbc.sql("SELECT epoch FROM security_epoch WHERE id = 1 FOR SHARE")
                .query(Long.class)
                .optional();
        return epochs();
    }

    private Epochs epochs(String stored) {
        return jdbc.sql("SELECT coalesce((" + stored + "), -1) AS security, "
                        + "coalesce((SELECT epoch FROM directory_head WHERE id = 1), 0) AS directory")
                .query((row, n) -> new Epochs(row.getLong("security"), row.getLong("directory")))
                .single();
    }
}
