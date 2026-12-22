package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.CurrencyUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Finds the Ledger accounts that belong to no wallet of a scope. */
public final class Orphans {

    private Orphans() {}

    /**
     * @param accounts must have been listed before the wallets: a wallet exists before its first
     *     journal, so an account listed earlier belongs to a listed wallet or to none
     * @param wallets the currency of every wallet of the scope
     * @return the orphans in the order of the accounts
     */
    public static List<Orphan> find(List<PlayerCashAccount> accounts, Map<UUID, CurrencyUnit> wallets) {
        Map<String, UUID> byReference =
                wallets.keySet().stream().collect(Collectors.toMap(UUID::toString, Function.identity()));
        return accounts.stream()
                .flatMap(account -> {
                    Optional<UUID> wallet = Optional.ofNullable(byReference.get(account.accountRef()));
                    if (wallet.isPresent() && wallets.get(wallet.get()).code().equals(account.currency())) {
                        return java.util.stream.Stream.empty();
                    }
                    String detail = wallet.isPresent()
                            ? "Player cash lines in a currency the wallet does not hold"
                            : "Player cash lines that match no wallet of the scope";
                    return java.util.stream.Stream.of(
                            new Orphan(wallet.orElse(null), account.accountRef(), account.currency(), detail));
                })
                .toList();
    }
}
