package com.ebenyra.wallet.domain.core.entities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.events.WalletEvent;
import com.ebenyra.wallet.domain.core.valueobjects.Balance;
import com.ebenyra.wallet.domain.core.valueobjects.CaptureTerms;
import com.ebenyra.wallet.domain.core.valueobjects.Denial;
import com.ebenyra.wallet.domain.core.valueobjects.HoldState;
import com.ebenyra.wallet.domain.core.valueobjects.MovementKind;
import com.ebenyra.wallet.domain.core.valueobjects.Reason;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseRequest;
import com.ebenyra.wallet.domain.core.valueobjects.WalletStatus;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** The invariants of the wallet aggregate, without a framework or a database. */
class WalletTest {

    private static final long SEED = 20261129L;

    private static Money xts(String amount) {
        return Money.parse(amount, CurrencyUnit.XTS);
    }

    private static Wallet wallet(String available, String held) {
        return Wallet.stored(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new Balance(xts(available), xts(held)),
                WalletStatus.ACTIVE,
                null,
                0,
                7);
    }

    private static void assertProblem(ThrowingCallable call, ErrorKind kind, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(Problem.class, problem -> {
            assertThat(problem.kind()).isEqualTo(kind);
            assertThat(problem.code()).isEqualTo(code);
        });
    }

    private static BalanceChange placed(Wallet wallet, String amount) {
        HoldDecision decision = wallet.hold(UUID.randomUUID(), xts(amount), UUID.randomUUID());
        assertThat(decision).isInstanceOf(HoldDecision.Placed.class);
        return ((HoldDecision.Placed) decision).change();
    }

    @Test
    void aHoldMovesSpendableFundsToHeldAndAdvancesTheVersionOnce() {
        BalanceChange change = placed(wallet("100.00", "0.00"), "30.00");

        assertThat(change.after().balance()).isEqualTo(new Balance(xts("70.00"), xts("30.00")));
        assertThat(change.after().version()).isEqualTo(8);
        assertThat(change.movements()).singleElement().satisfies(movement -> {
            assertThat(movement.kind()).isEqualTo(MovementKind.HOLD);
            assertThat(movement.journalId()).isNull();
        });
        assertThat(change.opened()).get().extracting(Hold::state).isEqualTo(HoldState.ACTIVE);
        assertThat(change.event()).isInstanceOf(WalletEvent.FundsReserved.class);
    }

    @Test
    void insufficientFundsAndAFreezeDenyAHoldWithoutFailing() {
        Wallet poor = wallet("10.00", "90.00");
        assertThat(poor.hold(UUID.randomUUID(), xts("10.01"), UUID.randomUUID()))
                .isEqualTo(new HoldDecision.Denied(Denial.INSUFFICIENT_FUNDS));

        Wallet frozen = wallet("100.00", "0.00").freeze(new Reason("drift")).after();
        assertThat(frozen.hold(UUID.randomUUID(), xts("1000.00"), UUID.randomUUID()))
                .as("the freeze is reported before the funds")
                .isEqualTo(new HoldDecision.Denied(Denial.WALLET_BLOCKED));
    }

    @Test
    void aCaptureAccountsForTheWholeHoldAndCitesItsJournalOnPermanentMovements() {
        Wallet wallet = wallet("0.00", "100.00");
        Hold hold = new Hold(UUID.randomUUID(), wallet.id(), xts("100.00"), HoldState.ACTIVE, null);
        UUID journal = UUID.randomUUID();

        BalanceChange change = wallet.capture(
                hold, new CaptureTerms(xts("60.00"), xts("40.00"), xts("250.00")), UUID.randomUUID(), journal);

        assertThat(change.after().balance()).isEqualTo(new Balance(xts("290.00"), xts("0.00")));
        assertThat(change.movements())
                .extracting(Movement::kind)
                .containsExactly(MovementKind.CAPTURE, MovementKind.RELEASE, MovementKind.CREDIT);
        assertThat(change.movements()).extracting(Movement::journalId).containsExactly(journal, null, journal);
        assertThat(change.primaryMovement())
                .isEqualTo(change.movements().getFirst().id());
        assertThat(change.ended()).get().satisfies(end -> {
            assertThat(end.state()).isEqualTo(HoldState.CAPTURED);
            assertThat(end.captured().plus(end.released())).isEqualTo(hold.amount());
        });
    }

    @Test
    void aHoldEndsOnceAndOnlyWithItsExactAmount() {
        Wallet wallet = wallet("0.00", "100.00");
        Hold active = new Hold(UUID.randomUUID(), wallet.id(), xts("100.00"), HoldState.ACTIVE, null);
        assertProblem(
                () -> wallet.capture(
                        active,
                        new CaptureTerms(xts("99.99"), xts("0.00"), xts("0.00")),
                        UUID.randomUUID(),
                        UUID.randomUUID()),
                ErrorKind.CONFLICT,
                "HOLD_AMOUNT_MISMATCH");
        for (HoldState terminal : List.of(HoldState.CAPTURED, HoldState.RELEASED)) {
            Hold ended = new Hold(UUID.randomUUID(), wallet.id(), xts("100.00"), terminal, null);
            assertProblem(() -> wallet.release(ended, UUID.randomUUID()), ErrorKind.CONFLICT, "HOLD_TERMINAL");
        }
    }

    @Test
    void aDecidedHoldCanOnlyBeEndedByTheOperationThatDecidedIt() {
        Wallet wallet = wallet("0.00", "100.00");
        UUID decider = UUID.randomUUID();
        Hold bound = new Hold(UUID.randomUUID(), wallet.id(), xts("100.00"), HoldState.ACTIVE, decider);
        CaptureTerms terms = new CaptureTerms(xts("100.00"), xts("0.00"), xts("0.00"));

        assertProblem(() -> wallet.release(bound, UUID.randomUUID()), ErrorKind.CONFLICT, "HOLD_DECIDED");
        assertProblem(
                () -> wallet.capture(bound, terms, UUID.randomUUID(), UUID.randomUUID()),
                ErrorKind.CONFLICT,
                "HOLD_DECIDED");
        assertThat(wallet.bind(bound, UUID.randomUUID())).contains(Denial.HOLD_DECIDED);
        assertThat(wallet.bind(bound, decider)).isEmpty();
        assertThat(wallet.capture(bound, terms, decider, UUID.randomUUID()).ended())
                .isPresent();
    }

    @Test
    void anEndedHoldCannotBeBound() {
        Wallet wallet = wallet("0.00", "100.00");
        for (HoldState terminal : List.of(HoldState.CAPTURED, HoldState.RELEASED)) {
            Hold ended = new Hold(UUID.randomUUID(), wallet.id(), xts("100.00"), terminal, null);
            assertThat(wallet.bind(ended, UUID.randomUUID())).contains(Denial.HOLD_DECIDED);
        }
    }

    @Test
    void theAggregateRefusesAHoldOfAnotherWallet() {
        Wallet wallet = wallet("0.00", "100.00");
        Hold foreign = new Hold(UUID.randomUUID(), UUID.randomUUID(), xts("100.00"), HoldState.ACTIVE, null);
        CaptureTerms terms = new CaptureTerms(xts("100.00"), xts("0.00"), xts("0.00"));

        assertThatThrownBy(() -> wallet.release(foreign, UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> wallet.capture(foreign, terms, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void captureTermsRefuseNonPositiveCaptureAndNegativeParts() {
        for (List<String> terms : List.of(
                List.of("0.00", "0.00", "0.00"), List.of("1.00", "-0.01", "0.00"), List.of("1.00", "0.00", "-0.01"))) {
            assertProblem(
                    () -> new CaptureTerms(xts(terms.get(0)), xts(terms.get(1)), xts(terms.get(2))),
                    ErrorKind.INVALID,
                    "INVALID_AMOUNT");
        }
    }

    @Test
    void aFrozenWalletStillSettlesAndAcceptsConfirmedFunds() {
        Wallet frozen = wallet("0.00", "10.00").freeze(new Reason("drift")).after();
        Hold hold = new Hold(UUID.randomUUID(), frozen.id(), xts("10.00"), HoldState.ACTIVE, null);

        assertThat(frozen.release(hold, UUID.randomUUID()).after().balance())
                .isEqualTo(new Balance(xts("10.00"), xts("0.00")));
        assertThat(frozen.credit(xts("5.00"), UUID.randomUUID(), UUID.randomUUID())
                        .after()
                        .status())
                .isEqualTo(WalletStatus.FROZEN);
    }

    @Test
    void aFurtherFreezeKeepsTheFirstReasonAndAdvancesTheSequence() {
        StatusChange first = wallet("1.00", "0.00").freeze(new Reason("first"));
        StatusChange second = first.after().freeze(new Reason("second"));

        assertThat(first.event()).isInstanceOf(WalletEvent.Frozen.class);
        assertThat(second.event()).isInstanceOf(WalletEvent.FreezeReaffirmed.class);
        assertThat(second.after().frozenReason()).isEqualTo("first");
        assertThat(second.after().freezeSequence()).isEqualTo(2);
        assertThat(second.after().version()).isEqualTo(9);
    }

    @Test
    void onlyAnotherPrincipalReleasesAndOnlyTheCurrentFreeze() {
        Wallet frozen = wallet("1.00", "0.00").freeze(new Reason("drift")).after();
        ReleaseRequest request = new ReleaseRequest(UUID.randomUUID(), frozen.freezeSequence(), "maker");

        assertProblem(() -> frozen.approveRelease(request, "maker"), ErrorKind.FORBIDDEN, "SAME_PRINCIPAL");
        Wallet frozenAgain = frozen.freeze(new Reason("new evidence")).after();
        assertProblem(
                () -> frozenAgain.approveRelease(request, "checker"),
                ErrorKind.CONFLICT,
                "RELEASE_REQUEST_NOT_PENDING");
        Wallet released = frozen.approveRelease(request, "checker").after();
        assertThat(released.status()).isEqualTo(WalletStatus.ACTIVE);
        assertThat(released.frozenReason()).isNull();
        assertThat(released.freezeSequence()).isEqualTo(frozen.freezeSequence());
        assertProblem(() -> released.approveRelease(request, "checker"), ErrorKind.CONFLICT, "WALLET_NOT_FROZEN");
    }

    @Test
    void aReasonIsRequiredAndBounded() {
        for (String text : new String[] {null, "", "   ", "x".repeat(201)}) {
            assertProblem(() -> new Reason(text), ErrorKind.INVALID, "REASON_REQUIRED");
        }
        assertThat(new Reason("x".repeat(200)).text()).hasSize(200);
    }

    @Test
    void theAggregateItselfRefusesANonPositiveAmount() {
        Wallet wallet = wallet("10.00", "0.00");
        for (String amount : List.of("0.00", "-1.00")) {
            assertProblem(
                    () -> wallet.hold(UUID.randomUUID(), xts(amount), UUID.randomUUID()),
                    ErrorKind.INVALID,
                    "INVALID_AMOUNT");
            assertProblem(
                    () -> wallet.credit(xts(amount), UUID.randomUUID(), UUID.randomUUID()),
                    ErrorKind.INVALID,
                    "INVALID_AMOUNT");
        }
    }

    @Test
    void aReleaseCanOnlyBeRequestedForAFrozenWalletAndIsBoundToThatFreeze() {
        assertProblem(
                () -> wallet("1.00", "0.00").requestRelease(UUID.randomUUID(), "maker"),
                ErrorKind.CONFLICT,
                "WALLET_NOT_FROZEN");
        Wallet frozen = wallet("1.00", "0.00").freeze(new Reason("drift")).after();
        assertThat(frozen.requestRelease(UUID.randomUUID(), "maker").freezeSequence())
                .isEqualTo(frozen.freezeSequence());
    }

    /** Every change equals the net effect of its movements, which the database also asserts. */
    @Test
    void randomDecisionSequencesStayExplainedByTheirMovements() {
        Random random = new Random(SEED);
        Wallet wallet = wallet("1000.00", "0.00");
        java.util.Deque<Hold> open = new java.util.ArrayDeque<>();
        for (int step = 0; step < 500; step++) {
            Money amount = Money.ofMinor(CurrencyUnit.XTS, 1 + random.nextInt(20_000));
            BalanceChange change;
            if (open.isEmpty() || random.nextInt(3) == 0) {
                if (!(wallet.hold(UUID.randomUUID(), amount, UUID.randomUUID())
                        instanceof HoldDecision.Placed placed)) {
                    continue;
                }
                change = placed.change();
                open.add(change.opened().orElseThrow());
            } else if (random.nextBoolean()) {
                change = wallet.release(open.pop(), UUID.randomUUID());
            } else {
                Hold hold = open.pop();
                Money zero = Money.zero(CurrencyUnit.XTS);
                change = wallet.capture(
                        hold, new CaptureTerms(hold.amount(), zero, amount), UUID.randomUUID(), UUID.randomUUID());
            }
            assertExplained(wallet, change);
            wallet = change.after();
            Money held = open.stream().map(Hold::amount).reduce(Money.zero(CurrencyUnit.XTS), Money::plus);
            assertThat(wallet.balance().held())
                    .as("seed %d step %d", SEED, step)
                    .isEqualTo(held);
        }
    }

    private static void assertExplained(Wallet before, BalanceChange change) {
        Money available = before.balance().available();
        Money held = before.balance().held();
        for (Movement movement : change.movements()) {
            switch (movement.kind()) {
                case HOLD -> {
                    available = available.minus(movement.amount());
                    held = held.plus(movement.amount());
                }
                case RELEASE -> {
                    available = available.plus(movement.amount());
                    held = held.minus(movement.amount());
                }
                case CAPTURE -> held = held.minus(movement.amount());
                case CREDIT -> available = available.plus(movement.amount());
                default -> throw new IllegalStateException("Unknown movement " + movement.kind());
            }
        }
        assertThat(change.after().balance()).isEqualTo(new Balance(available, held));
        assertThat(change.after().version()).isEqualTo(before.version() + 1);
    }
}
