package com.ebenyra.ledger.dataaccess.journal.adapters;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalLineRow;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalRow;
import com.ebenyra.ledger.dataaccess.journal.mappers.JournalRowMapper;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.entities.JournalEntry;
import com.ebenyra.ledger.domain.core.valueobjects.IntentClaim;
import com.ebenyra.ledger.domain.service.ports.dataaccess.JournalRepository;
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
        JournalRow row = JournalRowMapper.toRow(journal);
        // No conflict target: every uniqueness guarantee of a journal arbitrates here.
        int inserted = jdbc.sql("""
                        INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash,
                            operation_id, currency, reversal_of, intent_hash, reservation_id)
                        VALUES (:id, :tenant, :book, :key, :hash, :operation, :currency,
                            CAST(:reversalOf AS uuid), :intent, CAST(:reservation AS uuid))
                        ON CONFLICT DO NOTHING""")
                .param("id", row.id())
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .param("hash", payloadHash)
                .param("operation", row.operationId())
                .param("currency", row.currency())
                .param("reversalOf", row.reversalOf())
                .param("intent", claim.intentHash())
                .param("reservation", claim.reservationId())
                .update();
        if (inserted == 0) {
            return false;
        }
        int lineNo = 1;
        for (JournalEntry entry : journal.entries()) {
            JournalLineRow line = JournalRowMapper.toRow(entry);
            jdbc.sql("""
                            INSERT INTO journal_line (journal_id, line_no, account, account_ref, side,
                                amount_minor)
                            VALUES (:journal, :lineNo, :account, :ref, :side, :amount)""")
                    .param("journal", row.id())
                    .param("lineNo", lineNo++)
                    .param("account", line.account())
                    .param("ref", line.accountRef())
                    .param("side", line.side())
                    .param("amount", line.amountMinor())
                    .update();
        }
        return true;
    }

    @Override
    public Optional<Journal> find(Scope scope, UUID journalId) {
        return jdbc.sql("""
                        SELECT operation_id, currency, reversal_of FROM journal
                        WHERE id = :id AND tenant_id = :tenant AND book_id = :book""")
                .param("id", journalId)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .query((row, n) -> new JournalRow(
                        journalId,
                        row.getObject("operation_id", UUID.class),
                        row.getString("currency"),
                        row.getObject("reversal_of", UUID.class)))
                .optional()
                .map(header ->
                        JournalRowMapper.toDomain(header, entries(journalId, CurrencyUnit.of(header.currency()))));
    }

    private List<JournalEntry> entries(UUID journalId, CurrencyUnit currency) {
        return jdbc
                .sql("""
                        SELECT account, account_ref, side, amount_minor FROM journal_line
                        WHERE journal_id = :id ORDER BY line_no""")
                .param("id", journalId)
                .query((row, n) -> new JournalLineRow(
                        row.getString("account"),
                        row.getString("account_ref"),
                        row.getString("side"),
                        row.getLong("amount_minor")))
                .list()
                .stream()
                .map(line -> JournalRowMapper.toDomain(line, currency))
                .toList();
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
