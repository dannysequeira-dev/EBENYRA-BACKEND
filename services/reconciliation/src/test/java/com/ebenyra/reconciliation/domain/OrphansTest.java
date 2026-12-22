package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.money.CurrencyUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** An orphan that names a wallet freezes it, so this match must not drift. */
class OrphansTest {

    @Test
    void onlyAccountsThatNoWalletExplainsAreOrphansInTheirListedOrder() {
        UUID wallet = UUID.randomUUID();
        UUID unknown = UUID.randomUUID();

        List<Orphan> orphans = Orphans.find(
                List.of(
                        new PlayerCashAccount(unknown.toString(), "XTS"),
                        new PlayerCashAccount(wallet.toString(), "XTS"),
                        new PlayerCashAccount(wallet.toString(), "EUR"),
                        new PlayerCashAccount("not-a-wallet", "XTS")),
                Map.of(wallet, CurrencyUnit.XTS));

        assertThat(orphans)
                .containsExactly(
                        new Orphan(
                                null, unknown.toString(), "XTS", "Player cash lines that match no wallet of the scope"),
                        new Orphan(
                                wallet,
                                wallet.toString(),
                                "EUR",
                                "Player cash lines in a currency the wallet does not hold"),
                        new Orphan(null, "not-a-wallet", "XTS", "Player cash lines that match no wallet of the scope"));
    }
}
