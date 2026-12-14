package com.ebenyra.ledger.adapter.out.persistence;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.domain.Account;
import com.ebenyra.ledger.domain.IntentClaim;
import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.ledger.domain.JournalEntry;
import com.ebenyra.ledger.domain.Side;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Plain SQL, so that the write set stays explicit (ADR-013). */
@Repository
public class JdbcJournalRepository implements JournalRepository {

    private final JdbcClient jdbc;

    public JdbcJournalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean add(Scope scope, Journal journal, String postingKey, String payloadHash, IntentClaim claim) {
        // No conflict target: every uniqueness guarantee of a journal arbitrates here.
        int inserted = jdbc.sql("""
                        INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash,
                            operation_id, currency, reversal_of, intent_hash, reservation_id)
                        VALUES (:id, :tenant, :book, :key, :hash, :operation, :currency,
                            CAST(:reversalOf AS uuid), :intent, CAST(:reservation AS uuid))
                        ON CONFLICT DO NOTHING""")
                .param("id", journal.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .param("hash", payloadHash)
                .param("operation", journal.operationId())
                .param("currency", journal.currency().code())
                .param("reversalOf", journal.reversalOf())
                .param("intent", claim.intentHash())
                .param("reservation", claim.reservationId())
                .update();
        if (inserted == 0) {
            return false;
        }
        int lineNo = 1;
        for (JournalEntry entry : journal.entries()) {
            jdbc.sql("""
                            INSERT INTO journal_line (journal_id, line_no, account, account_ref, side,
                                amount_minor)
                            VALUES (:journal, :lineNo, :account, :ref, :side, :amount)""")
                    .param("journal", journal.id())
                    .param("lineNo", lineNo++)
                    .param("account", entry.account().name())
                    .param("ref", entry.accountRef())
                    .param("side", entry.side().name())
                    .param("amount", entry.amount().minorUnits())
                    .update();
        }
        return true;
    }

    @Override
    public Optional<Journal> find(Scope scope, UUID journalId) {
        record Header(UUID operationId, String currency, UUID reversalOf) {}
        return jdbc.sql("""
                        SELECT operation_id, currency, reversal_of FROM journal
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book""")
                .param("id", journalId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new Header(
                        row.getObject("operation_id", UUID.class),
                        row.getString("currency"),
                        row.getObject("reversal_of", UUID.class)))
                .optional()
                .map(header -> {
                    CurrencyUnit currency = CurrencyUnit.of(header.currency());
                    return Journal.stored(
                            journalId,
                            header.operationId(),
                            currency,
                            header.reversalOf(),
                            entries(journalId, currency));
                });
    }

    private List<JournalEntry> entries(UUID journalId, CurrencyUnit currency) {
        return jdbc.sql("""
                        SELECT account, account_ref, side, amount_minor FROM journal_line
                        WHERE journal_id = :id ORDER BY line_no""")
                .param("id", journalId)
                .query((row, n) -> new JournalEntry(
                        Account.valueOf(row.getString("account")),
                        row.getString("account_ref"),
                        Side.valueOf(row.getString("side")),
                        Money.ofMinor(currency, row.getLong("amount_minor"))))
                .list();
    }

    @Override
    public Optional<RecordedIntent> findIntent(Scope scope, UUID operationId) {
        return jdbc.sql("""
                        SELECT id, intent_hash FROM journal
                        WHERE tenant_id = :tenant AND book_id = :book AND operation_id = :operation""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("operation", operationId)
                .query((row, n) -> new RecordedIntent(row.getObject("id", UUID.class), row.getString("intent_hash")))
                .optional();
    }

    @Override
    public Optional<Posting> findPosting(Scope scope, String postingKey) {
        return jdbc.sql("""
                        SELECT id, payload_hash FROM journal
                        WHERE tenant_id = :tenant AND book_id = :book AND posting_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .query((row, n) -> new Posting(row.getObject("id", UUID.class), row.getString("payload_hash")))
                .optional();
    }

    @Override
    public Optional<RecordedPosting> findRecordedPosting(Scope scope, String postingKey) {
        return jdbc.sql("""
                        SELECT id, operation_id, intent_hash FROM journal
                        WHERE tenant_id = :tenant AND book_id = :book AND posting_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .query((row, n) -> new RecordedPosting(
                        row.getObject("id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        row.getString("intent_hash")))
                .optional();
    }
}
