package com.ebenyra.ledger.domain.service.mappers;

import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.valueobjects.JournalFact;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashReference;
import com.ebenyra.ledger.domain.core.valueobjects.PostingInstruction;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.response.JournalFactView;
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
                                : new PostingInstruction(line.account(), line.accountRef(), line.side(), line.amount()))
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
                                entry.account(),
                                entry.accountRef(),
                                entry.side(),
                                entry.amount().toAmountString()))
                        .toList());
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
