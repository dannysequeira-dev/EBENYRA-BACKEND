package com.ebenyra.wallet.adapter.out.persistence;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.wallet.application.port.WalletHistory;
import com.ebenyra.wallet.domain.Hold;
import com.ebenyra.wallet.domain.HoldState;
import com.ebenyra.wallet.domain.Movement;
import com.ebenyra.wallet.domain.MovementKind;
import com.ebenyra.wallet.domain.OperationEffects;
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
    public List<Hold> holds(UUID walletId, CurrencyUnit currency) {
        return jdbc.sql("""
                        SELECT h.hold_id, h.wallet_id, h.amount_minor, h.state, d.operation_id AS decided_by
                        FROM fund_hold h LEFT JOIN hold_decision d ON d.hold_id = h.hold_id
                        WHERE h.wallet_id = :id ORDER BY h.hold_id""")
                .param("id", walletId)
                .query((row, n) -> new Hold(
                        row.getObject("hold_id", UUID.class),
                        row.getObject("wallet_id", UUID.class),
                        Money.ofMinor(currency, row.getLong("amount_minor")),
                        HoldState.valueOf(row.getString("state")),
                        row.getObject("decided_by", UUID.class)))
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

    @Override
    public List<OperationEffects> operationEffects(Scope scope, UUID walletId) {
        return jdbc.sql("""
                        SELECT e.operation_id, c.intent_hash,
                            array_agg(DISTINCT e.effect ORDER BY e.effect) AS effects
                        FROM (
                            SELECT opened_operation_id AS operation_id, 'HOLD' AS effect
                                FROM fund_hold WHERE wallet_id = :wallet
                            UNION ALL
                            SELECT d.operation_id, 'DECISION'
                                FROM hold_decision d JOIN fund_hold h ON h.hold_id = d.hold_id
                                WHERE h.wallet_id = :wallet
                            UNION ALL
                            SELECT operation_id, kind FROM wallet_movement
                                WHERE wallet_id = :wallet AND kind <> 'HOLD'
                        ) e
                        LEFT JOIN operation_claim c ON c.tenant_id = :tenant AND c.book_id = :book
                            AND c.operation_id = e.operation_id
                        GROUP BY e.operation_id, c.intent_hash ORDER BY e.operation_id""")
                .param("wallet", walletId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new OperationEffects(
                        row.getObject("operation_id", UUID.class), row.getString("intent_hash"), List.of((String[])
                                row.getArray("effects").getArray())))
                .list();
    }
}
