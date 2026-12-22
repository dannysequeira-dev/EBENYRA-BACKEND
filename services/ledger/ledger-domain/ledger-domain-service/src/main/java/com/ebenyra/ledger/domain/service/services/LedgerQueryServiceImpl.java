package com.ebenyra.ledger.domain.service.services;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.service.dto.response.JournalFactView;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import com.ebenyra.ledger.domain.service.dto.response.OwnerReceipt;
import com.ebenyra.ledger.domain.service.dto.response.PlayerCashReferenceView;
import com.ebenyra.ledger.domain.service.dto.response.WalletJournals;
import com.ebenyra.ledger.domain.service.mappers.JournalViews;
import com.ebenyra.ledger.domain.service.ports.dataaccess.JournalRepository;
import com.ebenyra.ledger.domain.service.ports.dataaccess.PlayerCashPositions;
import com.ebenyra.ledger.domain.service.ports.input.service.LedgerQueryService;
import java.util.List;
import java.util.UUID;

/** See {@link LedgerQueryService}. */
public class LedgerQueryServiceImpl implements LedgerQueryService {

    private final JournalRepository journals;
    private final PlayerCashPositions positions;
    private final UnitOfWork transaction;

    public LedgerQueryServiceImpl(JournalRepository journals, PlayerCashPositions positions, UnitOfWork transaction) {
        this.journals = journals;
        this.positions = positions;
        this.transaction = transaction;
    }

    @Override
    public JournalView get(Scope scope, UUID journalId) {
        return transaction.readOnly(
                () -> JournalViews.of(journals.find(scope, journalId).orElseThrow(Problem::notFound)));
    }

    @Override
    public String playerCashPosition(Scope scope, UUID walletId, CurrencyUnit currency) {
        return transaction.readOnly(
                () -> positions.position(scope, walletId, currency).toAmountString());
    }

    @Override
    public WalletJournals playerCashJournals(Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int size) {
        return transaction.readOnly(() -> {
            // One journal more than asked tells whether another page exists.
            List<PlayerCashMovement> found = positions.journals(scope, walletId, currency, after, size + 1);
            UUID next = found.size() > size ? found.get(size - 1).journalId() : null;
            return new WalletJournals(
                    found.stream().limit(size).map(JournalViews::of).toList(), next);
        });
    }

    @Override
    public List<JournalFactView> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency) {
        return transaction.readOnly(() -> positions.journalFacts(scope, walletId, currency).stream()
                .map(JournalViews::of)
                .toList());
    }

    @Override
    public List<PlayerCashReferenceView> playerCashReferences(
            Scope scope, String afterRef, String afterCurrency, int limit) {
        return transaction.readOnly(() -> positions.references(scope, afterRef, afterCurrency, limit).stream()
                .map(JournalViews::of)
                .toList());
    }

    @Override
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
