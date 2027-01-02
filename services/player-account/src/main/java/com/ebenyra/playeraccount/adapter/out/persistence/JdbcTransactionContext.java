package com.ebenyra.playeraccount.adapter.out.persistence;

import com.ebenyra.playeraccount.application.port.TransactionContext;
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
    public Instant now() {
        return jdbc.sql("SELECT clock_timestamp() AS now")
                .query((row, n) -> Sql.instant(row, "now"))
                .single();
    }

    @Override
    public Epochs epochs() {
        return jdbc.sql("SELECT coalesce((SELECT epoch FROM security_epoch WHERE id = 1), -1) AS security, "
                        + "coalesce((SELECT opened_epoch FROM account_head WHERE id = 1), 0) AS opened")
                .query((row, n) -> new Epochs(row.getLong("security"), row.getLong("opened")))
                .single();
    }

    @Override
    public Epochs lockEpochs() {
        // The stored epoch first, on its own: the lock is taken before anything else is read.
        jdbc.sql("SELECT epoch FROM security_epoch WHERE id = 1 FOR SHARE")
                .query(Long.class)
                .optional();
        return epochs();
    }

    @Override
    public void opened(long epoch) {
        jdbc.sql("UPDATE account_head SET opened_epoch = ? WHERE id = 1 AND opened_epoch < ?")
                .params(epoch, epoch)
                .update();
    }
}
