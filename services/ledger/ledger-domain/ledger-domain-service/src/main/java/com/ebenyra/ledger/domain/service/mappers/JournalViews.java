package com.ebenyra.ledger.domain.service.mappers;

import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.JournalFact;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashReference;
import com.ebenyra.ledger.domain.core.valueobjects.PostingInstruction;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.response.JournalAccount;
import com.ebenyra.ledger.domain.service.dto.response.JournalFactView;
import com.ebenyra.ledger.domain.service.dto.response.JournalSide;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import com.ebenyra.ledger.domain.service.dto.response.PlayerCashReferenceView;
import com.ebenyra.ledger.domain.service.dto.response.WalletJournal;
import java.util.List;

/** Between the contracts of the use cases and the journal. */
public final class JournalViews {

    private JournalViews() {}

    /** An absent list and an absent line stay absent: the journal is what refuses them. */
    public static List<PostingInstruction> instructions(List<PostingLine> lines) {
        return lines == null
                ? null
                : lines.stream()
                        .map(line -> line == null
                                ? null
                                : new PostingInstruction(
                                        named(line.account(), Account.class),
                                        line.accountRef(),
                                        named(line.side(), Side.class),
                                        line.amount()))
                        .toList();
    }

    public static JournalView of(Journal journal) {
        return new JournalView(
                journal.id(),
                journal.operationId(),
                journal.currency().code(),
                journal.reversalOf(),
                journal.entries().stream()
                        .map(entry -> new JournalView.Line(
                                named(entry.account(), JournalAccount.class),
                                entry.accountRef(),
                                named(entry.side(), JournalSide.class),
                                entry.amount().toAmountString()))
                        .toList());
    }

    /**
     * The constant of the same name, or null for an absent one. The constant names of the contracts and of the core are
     * the same by construction, and a test of the mapper states it.
     */
    private static <T extends Enum<T>> T named(Enum<?> source, Class<T> target) {
        return source == null ? null : Enum.valueOf(target, source.name());
    }

    public static WalletJournal of(PlayerCashMovement movement) {
        return new WalletJournal(
                movement.journalId(),
                movement.operationId(),
                movement.debit().toAmountString(),
                movement.credit().toAmountString());
    }

    public static JournalFactView of(JournalFact fact) {
        return new JournalFactView(
                fact.journalId(), fact.operationId(), fact.intentHash(), fact.reservationId(), fact.reversalOf());
    }

    public static PlayerCashReferenceView of(PlayerCashReference reference) {
        return new PlayerCashReferenceView(reference.accountRef(), reference.currency());
    }
}
