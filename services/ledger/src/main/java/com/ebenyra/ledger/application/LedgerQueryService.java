package com.ebenyra.ledger.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.application.port.PlayerCashPositions;
import com.ebenyra.ledger.domain.JournalFact;
import com.ebenyra.ledger.domain.PlayerCashMovement;
import com.ebenyra.ledger.domain.PlayerCashReference;
import java.util.List;
import java.util.UUID;

/** The queries on the ledger. */
public class LedgerQueryService {

    private final JournalRepository journals;
    private final PlayerCashPositions positions;
    private final UnitOfWork transaction;

    public LedgerQueryService(JournalRepository journals, PlayerCashPositions positions, UnitOfWork transaction) {
        this.journals = journals;
        this.positions = positions;
        this.transaction = transaction;
    }

    public JournalView get(Scope scope, UUID journalId) {
        return transaction.readOnly(
                () -> JournalView.of(journals.find(scope, journalId).orElseThrow(Problem::notFound)));
    }

    public String playerCashPosition(Scope scope, UUID walletId, CurrencyUnit currency) {
        return transaction.readOnly(
                () -> positions.position(scope, walletId, currency).toAmountString());
    }

    public WalletJournals playerCashJournals(Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int size) {
        return transaction.readOnly(() -> {
            // One journal more than asked tells whether another page exists.
            List<PlayerCashMovement> found = positions.journals(scope, walletId, currency, after, size + 1);
            UUID next = found.size() > size ? found.get(size - 1).journalId() : null;
            return new WalletJournals(
                    found.stream().limit(size).map(WalletJournal::of).toList(), next);
        });
    }

    /** One consistent read of the identity of every journal of a wallet. */
    public List<JournalFact> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency) {
        return transaction.readOnly(() -> positions.journalFacts(scope, walletId, currency));
    }

    /** So that reconciliation can find lines that no wallet explains. */
    public List<PlayerCashReference> playerCashReferences(
            Scope scope, String afterRef, String afterCurrency, int limit) {
        return transaction.readOnly(() -> positions.references(scope, afterRef, afterCurrency, limit));
    }

    /**
     * Read only: the journal that a posting key created, when it was recorded for the named operation and
     * intent. It writes nothing, in every recovery phase.
     */
    public OwnerReceipt receipt(Scope scope, String postingKey, UUID operationId, String intentHash) {
        return transaction.snapshot(() -> {
            JournalRepository.RecordedPosting recorded =
                    journals.findRecordedPosting(scope, postingKey).orElseThrow(Problem::notFound);
            if (recorded.intentHash() == null) {
                return new OwnerReceipt(postingKey, OwnerReceipt.Identity.UNRECORDED, null, null, null);
            }
            boolean same = recorded.operationId().equals(operationId)
                    && recorded.intentHash().equals(intentHash);
            return new OwnerReceipt(
                    postingKey,
                    same ? OwnerReceipt.Identity.MATCH : OwnerReceipt.Identity.MISMATCH,
                    recorded.operationId(),
                    recorded.intentHash(),
                    same ? get(scope, recorded.journalId()) : null);
        });
    }
}
