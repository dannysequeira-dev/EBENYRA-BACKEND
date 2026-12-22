package com.ebenyra.ledger.dataaccess.journal.mappers;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalFactRow;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalLineRow;
import com.ebenyra.ledger.dataaccess.journal.entities.JournalRow;
import com.ebenyra.ledger.dataaccess.journal.entities.PlayerCashMovementRow;
import com.ebenyra.ledger.dataaccess.journal.entities.PlayerCashReferenceRow;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.entities.JournalEntry;
import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.JournalFact;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashReference;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import java.util.List;

/** Rows to domain types and back. Amounts are stored in minor units, enum constants by their names. */
public final class JournalRowMapper {

    private JournalRowMapper() {}

    public static Journal toDomain(JournalRow row, List<JournalEntry> entries) {
        return Journal.stored(row.id(), row.operationId(), CurrencyUnit.of(row.currency()), row.reversalOf(), entries);
    }

    public static JournalEntry toDomain(JournalLineRow row, CurrencyUnit currency) {
        return new JournalEntry(
                Account.valueOf(row.account()),
                row.accountRef(),
                Side.valueOf(row.side()),
                Money.ofMinor(currency, row.amountMinor()));
    }

    public static JournalFact toDomain(JournalFactRow row) {
        return new JournalFact(row.id(), row.operationId(), row.intentHash(), row.reservationId(), row.reversalOf());
    }

    public static PlayerCashMovement toDomain(PlayerCashMovementRow row, CurrencyUnit currency) {
        return new PlayerCashMovement(
                row.id(),
                row.operationId(),
                Money.ofMinor(currency, row.debitMinor()),
                Money.ofMinor(currency, row.creditMinor()));
    }

    public static PlayerCashReference toDomain(PlayerCashReferenceRow row) {
        return new PlayerCashReference(row.accountRef(), row.currency());
    }

    public static JournalRow toRow(Journal journal) {
        return new JournalRow(
                journal.id(), journal.operationId(), journal.currency().code(), journal.reversalOf());
    }

    public static JournalLineRow toRow(JournalEntry entry) {
        return new JournalLineRow(
                entry.account().name(),
                entry.accountRef(),
                entry.side().name(),
                entry.amount().minorUnits());
    }
}
