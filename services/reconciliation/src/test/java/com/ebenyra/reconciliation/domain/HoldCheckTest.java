package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A stake that Transactions owns must be held, and nothing may be held that nobody owns. */
class HoldCheckTest {

    private static final UUID STAKE = UUID.randomUUID();

    private static Money xts(String amount) {
        return Money.parse(amount, CurrencyUnit.XTS);
    }

    private static List<Evaluator.Kind> kinds(String reservationState, String holdState, String held) {
        List<WalletHolds.Held> holds =
                holdState == null ? List.of() : List.of(new WalletHolds.Held(STAKE, xts(held), holdState, null));
        return HoldCheck.check(
                        new WalletHolds(1, holds),
                        new Obligations(
                                List.of(new Obligations.Reserved(STAKE, reservationState, xts("10.00"))), Set.of()))
                .stream()
                .map(Evaluator.Finding::kind)
                .toList();
    }

    @Test
    void everyStateAcceptsExactlyTheHoldItImplies() {
        for (String state : List.of(
                "RESERVED",
                "SETTLED_WIN",
                "SETTLED_LOSS",
                "SETTLED_PAYOUT",
                "VOIDED",
                "FINALIZE_PENDING",
                "RELEASE_PENDING",
                "REVERSAL_PENDING",
                "REVERSED")) {
            assertThat(kinds(state, null, null))
                    .as("%s without a hold", state)
                    .containsExactly(Evaluator.Kind.RESERVATION_WITHOUT_HOLD);
        }
        assertThat(kinds("RESERVE_PENDING", null, null)).isEmpty();
        assertThat(kinds("RESERVE_REJECTED", null, null)).isEmpty();
        assertThat(kinds("RESERVE_PENDING", "ACTIVE", "10.00")).isEmpty();
        assertThat(kinds("RESERVED", "ACTIVE", "10.00")).isEmpty();
        assertThat(kinds("FINALIZE_PENDING", "CAPTURED", "10.00")).isEmpty();
        assertThat(kinds("SETTLED_WIN", "CAPTURED", "10.00")).isEmpty();
        assertThat(kinds("VOIDED", "RELEASED", "10.00")).isEmpty();
        for (List<String> wrong : List.of(
                List.of("RESERVED", "RELEASED"),
                List.of("RESERVED", "CAPTURED"),
                List.of("SETTLED_WIN", "ACTIVE"),
                List.of("SETTLED_LOSS", "RELEASED"),
                List.of("VOIDED", "ACTIVE"),
                List.of("VOIDED", "CAPTURED"),
                List.of("RESERVE_REJECTED", "ACTIVE"),
                List.of("SOMETHING_NEW", "ACTIVE"))) {
            assertThat(kinds(wrong.get(0), wrong.get(1), "10.00"))
                    .as(wrong.toString())
                    .containsExactly(Evaluator.Kind.RESERVATION_STATE_MISMATCH);
        }
        assertThat(kinds("RESERVED", "ACTIVE", "9.99")).containsExactly(Evaluator.Kind.RESERVATION_STATE_MISMATCH);
    }

    @Test
    void aHoldThatNothingOwnsIsAFindingUnlessAReversalPlacedIt() {
        UUID reversal = UUID.randomUUID();
        WalletHolds holds = new WalletHolds(
                1,
                List.of(
                        new WalletHolds.Held(STAKE, xts("10.00"), "ACTIVE", null),
                        new WalletHolds.Held(reversal, xts("5.00"), "ACTIVE", null)));

        assertThat(HoldCheck.check(holds, new Obligations(List.of(), Set.of(reversal))))
                .extracting(Evaluator.Finding::kind)
                .containsExactly(Evaluator.Kind.ORPHAN_HOLD);
    }

    @Test
    void aDecidedHoldUnderAnUndecidedReservationContradictsIt() {
        for (String state : List.of("RESERVED", "RESERVE_PENDING")) {
            WalletHolds holds =
                    new WalletHolds(1, List.of(new WalletHolds.Held(STAKE, xts("10.00"), "ACTIVE", UUID.randomUUID())));

            assertThat(HoldCheck.check(
                            holds,
                            new Obligations(List.of(new Obligations.Reserved(STAKE, state, xts("10.00"))), Set.of())))
                    .extracting(Evaluator.Finding::kind)
                    .containsExactly(Evaluator.Kind.RESERVATION_STATE_MISMATCH);
        }
    }
}
