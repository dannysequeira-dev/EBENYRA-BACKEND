package com.ebenyra.ledger.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.valueobjects.JournalFact;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashMovement;
import com.ebenyra.ledger.domain.core.valueobjects.PlayerCashReference;
import java.util.List;
import java.util.UUID;

/** The read model of the player cash liability. It takes no decision. */
public interface PlayerCashPositions {

    /** The net credit position of one wallet. */
    Money position(Scope scope, UUID walletId, CurrencyUnit currency);

    /** The journals that moved one wallet's liability, by journal identifier after the cursor. */
    List<PlayerCashMovement> journals(Scope scope, UUID walletId, CurrencyUnit currency, UUID after, int limit);

    /** The identity of every journal that moved one wallet's liability, by journal identifier. */
    List<JournalFact> journalFacts(Scope scope, UUID walletId, CurrencyUnit currency);

    /** Every distinct player cash reference of a scope, whether or not a wallet exists for it. */
    List<PlayerCashReference> references(Scope scope, String afterRef, String afterCurrency, int limit);
}
