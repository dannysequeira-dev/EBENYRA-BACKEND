package com.ebenyra.ledger.dataaccess.journal.adapters;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalFactRow;
import com.ebenyra.ledger.dataaccess.journal.entities.PlayerCashMovementRow;
import com.ebenyra.ledger.dataaccess.journal.entities.PlayerCashReferenceRow;
import com.ebenyra.ledger.dataaccess.journal.mappers.JournalRowMapper;
import com.ebenyra.ledger.domain.core.valueobjects.JournalFact;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashReference;
import com.ebenyra.ledger.domain.service.ports.dataaccess.PlayerCashPositions;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The player cash queries over the journal lines. */
@Repository
public class JdbcPlayerCashPositions implements PlayerCashPositions {

    private final JdbcClient jdbc;

    public JdbcPlayerCashPositions(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Money position(Scope scope, UUID walletId, CurrencyUnit currency) {
        long minor = jdbc.sql("""
                        SELECT coalesce(sum(CASE l.side WHEN 'C' THEN l.amount_minor
                                                        ELSE -l.amount_minor END), 0)
                        FROM journal_line l JOIN journal j ON j.id = l.journal_id
                        WHERE j.tenant_id = :tenant AND j.book_id = :book AND j.currency = :currency
                            AND l.account = 'PLAYER_CASH_LIABILITY' AND l.account_ref = :wallet""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("currency", currency.code())
                .param("wallet", walletId.toString())
                .query(Long.class)
                .single();
        return Money.ofMinor(currency, minor);
    }

    @Override
    public List<JournalFact> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency) {
        return jdbc
                .sql("""
                        SELECT j.id, j.operation_id, j.intent_hash, j.reservation_id, j.reversal_of
                        FROM journal j
                        WHERE j.tenant_id = :tenant AND j.book_id = :book AND j.currency = :currency
                            AND EXISTS (SELECT 1 FROM journal_line l WHERE l.journal_id = j.id
                                AND l.account = 'PLAYER_CASH_LIABILITY' AND l.account_ref = :wallet)
                        ORDER BY j.id""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("currency", currency.code())
                .param("wallet", walletId.toString())
                .query((row, n) -> new JournalFactRow(
                        row.getObject("id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        row.getString("intent_hash"),
                        row.getObject("reservation_id", UUID.class),
                        row.getObject("reversal_of", UUID.class)))
                .list()
                .stream()
                .map(JournalRowMapper::toDomain)
                .toList();
    }

    @Override
    public List<PlayerCashMovement> journals(Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int limit) {
        return jdbc
                .sql("""
                        SELECT j.id, j.operation_id,
                            coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'D'), 0) AS debit,
                            coalesce(sum(l.amount_minor) FILTER (WHERE l.side = 'C'), 0) AS credit
                        FROM journal_line l JOIN journal j ON j.id = l.journal_id
                        WHERE j.tenant_id = :tenant AND j.book_id = :book AND j.currency = :currency
                            AND l.account = 'PLAYER_CASH_LIABILITY' AND l.account_ref = :wallet
                            AND (CAST(:after AS uuid) IS NULL OR j.id > CAST(:after AS uuid))
                        GROUP BY j.id, j.operation_id ORDER BY j.id LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("currency", currency.code())
                .param("wallet", walletId.toString())
                .param("after", after)
                .param("limit", limit)
                .query((row, n) -> new PlayerCashMovementRow(
                        row.getObject("id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        row.getLong("debit"),
                        row.getLong("credit")))
                .list()
                .stream()
                .map(movement -> JournalRowMapper.toDomain(movement, currency))
                .toList();
    }

    @Override
    public List<PlayerCashReference> references(Scope scope, String afterRef, String afterCurrency, int limit) {
        return jdbc
                .sql("""
                        SELECT DISTINCT l.account_ref COLLATE "C" AS account_ref, j.currency::text AS currency
                        FROM journal_line l JOIN journal j ON j.id = l.journal_id
                        WHERE j.tenant_id = :tenant AND j.book_id = :book
                            AND l.account = 'PLAYER_CASH_LIABILITY'
                            AND (l.account_ref COLLATE "C", j.currency::text) > (:afterRef, :afterCurrency)
                        ORDER BY 1, 2 LIMIT :limit""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("afterRef", afterRef)
                .param("afterCurrency", afterCurrency)
                .param("limit", limit)
                .query((row, n) -> new PlayerCashReferenceRow(row.getString("account_ref"), row.getString("currency")))
                .list()
                .stream()
                .map(JournalRowMapper::toDomain)
                .toList();
    }
}
