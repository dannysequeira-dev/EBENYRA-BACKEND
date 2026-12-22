package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.domain.Evaluator;
import com.ebenyra.reconciliation.domain.PlayerCashAccount;
import java.util.List;
import java.util.UUID;

/** Reads the Ledger. Missing evidence is a failure, never an answer. */
public interface LedgerSource {

    List<PlayerCashAccount> accounts(Scope scope);

    List<Evaluator.Journal> journals(Scope scope, UUID walletId, CurrencyUnit currency);
}
