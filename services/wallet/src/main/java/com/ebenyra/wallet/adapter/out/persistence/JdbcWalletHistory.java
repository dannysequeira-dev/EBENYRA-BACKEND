package com.ebenyra.wallet.adapter.out.persistence;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.wallet.application.port.WalletHistory;
import com.ebenyra.wallet.domain.Movement;
import com.ebenyra.wallet.domain.MovementKind;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Keyset-paged reads for reconciliation. */
@Repository
public class JdbcWalletHistory implements WalletHistory {

    private final JdbcClient jdbc;

    public JdbcWalletHistory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<UUID> walletIds(Scope scope, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT id FROM wallet_account WHERE tenant_id = :tenant AND book_id = :book
                            AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
                        ORDER BY id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("after", after)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    @Override
    public List<Movement> permanentMovements(UUID walletId, CurrencyUnit currency, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT id, kind, amount_minor, hold_id, operation_id, journal_id FROM wallet_movement
                        WHERE wallet_id = :id AND journal_id IS NOT NULL
                            AND (CAST(:after AS uuid) IS NULL OR id > CAST(:after AS uuid))
                        ORDER BY id LIMIT :limit""")
                .param("id", walletId)
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> new Movement(
                        row.getObject("id", UUID.class),
                        MovementKind.valueOf(row.getString("kind")),
                        Money.ofMinor(currency, row.getLong("amount_minor")),
                        row.getObject("hold_id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        row.getObject("journal_id", UUID.class)))
                .list();
    }
}
