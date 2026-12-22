package com.ebenyra.ledger.domain.service.ports.input.service;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.service.dto.response.JournalFactView;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import com.ebenyra.ledger.domain.service.dto.response.OwnerReceipt;
import com.ebenyra.ledger.domain.service.dto.response.PlayerCashReferenceView;
import com.ebenyra.ledger.domain.service.dto.response.WalletJournals;
import java.util.List;
import java.util.UUID;

/** The queries on the ledger. */
public interface LedgerQueryService {

    JournalView get(Scope scope, UUID journalId);

    String playerCashPosition(Scope scope, UUID walletId, CurrencyUnit currency);

    WalletJournals playerCashJournals(Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int size);

    /** One consistent read of the identity of every journal of a wallet. */
    List<JournalFactView> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency);

    /** So that reconciliation can find lines that no wallet explains. */
    List<PlayerCashReferenceView> playerCashReferences(Scope scope, String afterRef, String afterCurrency, int limit);

    /**
     * Read only: the journal that a posting key created, when it was recorded for the named operation and
     * intent. It writes nothing, in every recovery phase.
     */
    OwnerReceipt receipt(Scope scope, String postingKey, UUID operationId, String intentHash);
}
