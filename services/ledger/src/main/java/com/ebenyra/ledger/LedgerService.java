package com.ebenyra.ledger;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import com.ebenyra.platform.ApiException;
import com.ebenyra.platform.Outbox;
import com.ebenyra.platform.core.RequestHash;
import com.ebenyra.platform.core.Scope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Posts and reverses balanced journals. There is no update or delete operation. */
@Service
public class LedgerService {

    private static final int MAX_LINES = 16;

    private final JdbcClient jdbc;
    private final Outbox outbox;

    public LedgerService(JdbcClient jdbc, Outbox outbox) {
        this.jdbc = jdbc;
        this.outbox = outbox;
    }

    private record Existing(UUID id, String hash) {}

    @Transactional
    public JournalView post(Scope scope, String postingKey, UUID operationId, CurrencyUnit currency, List<Line> lines) {
        validate(currency, lines);
        List<Object> fields = new ArrayList<>(List.of("post", operationId, currency.code(), lines.size()));
        for (Line line : lines) {
            fields.add(line.account());
            fields.add(ref(line));
            fields.add(line.side());
            fields.add(Money.parse(line.amount(), currency).minorUnits());
        }
        return write(scope, postingKey, RequestHash.of(fields.toArray()), operationId, currency, null, lines);
    }

    @Transactional
    public JournalView reverse(Scope scope, UUID originalId, String postingKey, UUID operationId) {
        JournalView original = get(scope, originalId);
        if (original.reversalOf() != null) {
            throw ApiException.conflict("NOT_REVERSIBLE", "A reversal cannot be reversed");
        }
        List<Line> mirrored = original.lines().stream()
                .map(line -> new Line(
                        line.account(),
                        line.accountRef(),
                        line.side() == Line.Side.D ? Line.Side.C : Line.Side.D,
                        line.amount()))
                .toList();
        String hash = RequestHash.of("reverse", operationId, originalId);
        return write(scope, postingKey, hash, operationId, CurrencyUnit.of(original.currency()), originalId, mirrored);
    }

    @Transactional(readOnly = true)
    public JournalView get(Scope scope, UUID journalId) {
        record Header(UUID operationId, String currency, UUID reversalOf) {}
        Header header = jdbc.sql("""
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
                .orElseThrow(ApiException::notFound);
        CurrencyUnit currency = CurrencyUnit.of(header.currency());
        List<Line> lines = jdbc.sql("""
                        SELECT account, account_ref, side, amount_minor FROM journal_line
                        WHERE journal_id = :id ORDER BY line_no""")
                .param("id", journalId)
                .query((row, n) -> new Line(
                        Account.valueOf(row.getString("account")),
                        row.getString("account_ref"),
                        Line.Side.valueOf(row.getString("side")),
                        Money.ofMinor(currency, row.getLong("amount_minor")).toAmountString()))
                .list();
        return new JournalView(journalId, header.operationId(), header.currency(), header.reversalOf(), lines);
    }

    /** Net credit position of the player cash liability for one wallet. */
    @Transactional(readOnly = true)
    public String playerCashPosition(Scope scope, UUID walletId, CurrencyUnit currency) {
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
        return Money.ofMinor(currency, minor).toAmountString();
    }

    @Transactional(readOnly = true)
    public List<WalletJournal> playerCashJournals(
            Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int limit) {
        return jdbc.sql("""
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
                .query((row, n) -> new WalletJournal(
                        row.getObject("id", UUID.class),
                        row.getObject("operation_id", UUID.class),
                        Money.ofMinor(currency, row.getLong("debit")).toAmountString(),
                        Money.ofMinor(currency, row.getLong("credit")).toAmountString()))
                .list();
    }

    /**
     * Every distinct player cash reference of a scope, whether or not a wallet exists for it, so that
     * reconciliation can find lines that no wallet explains.
     */
    @Transactional(readOnly = true)
    public List<PlayerCashReference> playerCashReferences(
            Scope scope, String afterRef, String afterCurrency, int limit) {
        return jdbc.sql("""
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
                .query((row, n) -> new PlayerCashReference(row.getString("account_ref"), row.getString("currency")))
                .list();
    }

    private static String ref(Line line) {
        return line.accountRef() == null ? "" : line.accountRef();
    }

    private static void validate(CurrencyUnit currency, List<Line> lines) {
        if (lines == null || lines.size() < 2 || lines.size() > MAX_LINES) {
            throw ApiException.invalid("INVALID_JOURNAL", "A journal needs between 2 and 16 lines");
        }
        Money balance = Money.zero(currency);
        for (Line line : lines) {
            if (line == null || line.account() == null || line.side() == null) {
                throw ApiException.invalid("INVALID_JOURNAL", "Every line needs an account and a side");
            }
            Money amount = Money.parse(line.amount(), currency);
            if (!amount.isPositive()) {
                throw ApiException.invalid("INVALID_AMOUNT", "Line amounts must be positive");
            }
            boolean unqualified = line.account() == Account.SYNTHETIC_FUNDING_CLEARING;
            if (unqualified != ref(line).isEmpty() || !ref(line).matches("[A-Za-z0-9_-]{0,64}")) {
                throw ApiException.invalid("INVALID_JOURNAL", "The account reference is invalid");
            }
            balance = line.side() == Line.Side.D ? balance.plus(amount) : balance.minus(amount);
        }
        if (!balance.isZero()) {
            throw ApiException.invalid("UNBALANCED_JOURNAL", "Debits and credits differ");
        }
    }

    private JournalView write(
            Scope scope,
            String postingKey,
            String hash,
            UUID operationId,
            CurrencyUnit currency,
            UUID reversalOf,
            List<Line> lines) {
        if (postingKey == null || !postingKey.matches("[A-Za-z0-9._:-]{1,160}")) {
            throw ApiException.invalid("INVALID_COMMAND_KEY", "A well-formed posting key is required");
        }
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                        INSERT INTO journal (id, tenant_id, book_id, posting_key, payload_hash,
                            operation_id, currency, reversal_of)
                        VALUES (:id, :tenant, :book, :key, :hash, :operation, :currency,
                            CAST(:reversalOf AS uuid))
                        ON CONFLICT DO NOTHING""")
                .param("id", id)
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .param("hash", hash)
                .param("operation", operationId)
                .param("currency", currency.code())
                .param("reversalOf", reversalOf)
                .update();
        if (inserted == 0) {
            return replay(scope, postingKey, hash);
        }
        int lineNo = 1;
        for (Line line : lines) {
            jdbc.sql("""
                            INSERT INTO journal_line (journal_id, line_no, account, account_ref, side,
                                amount_minor)
                            VALUES (:journal, :lineNo, :account, :ref, :side, :amount)""")
                    .param("journal", id)
                    .param("lineNo", lineNo++)
                    .param("account", line.account().name())
                    .param("ref", ref(line))
                    .param("side", line.side().name())
                    .param("amount", Money.parse(line.amount(), currency).minorUnits())
                    .update();
        }
        outbox.append(
                scope,
                reversalOf == null ? "JournalPosted" : "JournalReversed",
                "Journal",
                id,
                1L,
                Map.of("operationId", operationId.toString(), "currency", currency.code()));
        return get(scope, id);
    }

    private JournalView replay(Scope scope, String postingKey, String hash) {
        Existing existing = jdbc.sql("""
                        SELECT id, payload_hash FROM journal
                        WHERE tenant_id = :tenant AND book_id = :book AND posting_key = :key""")
                .param("tenant", scope.tenantId())
                .param("book", scope.bookId())
                .param("key", postingKey)
                .query((row, n) -> new Existing(row.getObject("id", UUID.class), row.getString("payload_hash")))
                .optional()
                // Another uniqueness guarantee refused it: one reversal per journal, and one
                // journal per money operation.
                .orElseThrow(() -> ApiException.conflict(
                        "DUPLICATE_EFFECT", "The operation or the reversed journal was already posted"));
        if (!existing.hash().equals(hash)) {
            throw ApiException.conflict("IDEMPOTENCY_CONFLICT", "The posting key was used with another payload");
        }
        return get(scope, existing.id());
    }
}
