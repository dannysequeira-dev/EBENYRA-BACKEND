package com.ebenyra.ledger.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.ledger.domain.core.events.JournalEvent;
import com.ebenyra.ledger.domain.core.valueobjects.PostingInstruction;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The aggregate of S28: one balanced journal in one currency. It is immutable and has no decision
 * that changes it; a correction is a second journal that mirrors it.
 */
public final class Journal {

    private static final int MAX_LINES = 16;

    private final UUID id;
    private final UUID operationId;
    private final CurrencyUnit currency;
    private final UUID reversalOf;
    private final List<JournalEntry> entries;

    private Journal(UUID id, UUID operationId, CurrencyUnit currency, UUID reversalOf, List<JournalEntry> entries) {
        this.id = id;
        this.operationId = operationId;
        this.currency = currency;
        this.reversalOf = reversalOf;
        this.entries = List.copyOf(entries);
    }

    /** A new posting. Lines are checked one at a time, so the first bad line decides the error. */
    public static Journal post(UUID id, UUID operationId, CurrencyUnit currency, List<PostingInstruction> lines) {
        if (lines == null || lines.size() < 2 || lines.size() > MAX_LINES) {
            throw Problem.invalid("INVALID_JOURNAL", "A journal needs between 2 and 16 lines");
        }
        Money balance = Money.zero(currency);
        List<JournalEntry> entries = new ArrayList<>();
        for (PostingInstruction line : lines) {
            if (line == null || line.account() == null || line.side() == null) {
                throw Problem.invalid("INVALID_JOURNAL", "Every line needs an account and a side");
            }
            Money amount = Money.parse(line.amount(), currency);
            if (!amount.isPositive()) {
                throw Problem.invalid("INVALID_AMOUNT", "Line amounts must be positive");
            }
            String ref = line.accountRef() == null ? "" : line.accountRef();
            if (line.account().qualified() == ref.isEmpty() || !ref.matches("[A-Za-z0-9_-]{0,64}")) {
                throw Problem.invalid("INVALID_JOURNAL", "The account reference is invalid");
            }
            balance = line.side() == Side.D ? balance.plus(amount) : balance.minus(amount);
            entries.add(new JournalEntry(line.account(), ref, line.side(), amount));
        }
        if (!balance.isZero()) {
            throw Problem.invalid("UNBALANCED_JOURNAL", "Debits and credits differ");
        }
        return new Journal(id, operationId, currency, null, entries);
    }

    /** Rebuilds a stored journal. For repositories only: a stored journal is never refused. */
    public static Journal stored(
            UUID id, UUID operationId, CurrencyUnit currency, UUID reversalOf, List<JournalEntry> entries) {
        return new Journal(id, operationId, currency, reversalOf, entries);
    }

    /**
     * The mirror of this journal: every line in order with its side swapped. The posting rules are not
     * applied again, because what was accepted must stay reversible.
     */
    public Journal reversal(UUID reversalId, UUID reversalOperationId) {
        if (reversalOf != null) {
            throw Problem.conflict("NOT_REVERSIBLE", "A reversal cannot be reversed");
        }
        List<JournalEntry> mirrored = entries.stream()
                .map(entry -> new JournalEntry(
                        entry.account(), entry.accountRef(), entry.side().opposite(), entry.amount()))
                .toList();
        return new Journal(reversalId, reversalOperationId, currency, id, mirrored);
    }

    public JournalEvent event() {
        return reversalOf == null ? new JournalEvent.Posted(operationId) : new JournalEvent.Reversed(operationId);
    }

    public UUID id() {
        return id;
    }

    public UUID operationId() {
        return operationId;
    }

    public CurrencyUnit currency() {
        return currency;
    }

    public UUID reversalOf() {
        return reversalOf;
    }

    public List<JournalEntry> entries() {
        return entries;
    }
}
