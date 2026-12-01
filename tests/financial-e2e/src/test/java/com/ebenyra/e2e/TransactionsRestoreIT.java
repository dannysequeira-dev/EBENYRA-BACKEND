package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FH-1: the Transactions database alone is restored to a point before an accepted intent, and the
 * client sends the intent again. The owners still hold its effects and must recognise it.
 */
class TransactionsRestoreIT {

    private Kernel kernel;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterEach
    void stopServices() {
        kernel.close();
    }

    /** Runs the intent, then makes Transactions forget everything that happened after the call. */
    private Response acceptedThenForgotten(Supplier<Response> intent) {
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        Response accepted = succeeded(intent.get());
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        return accepted;
    }

    private String effects(UUID operation) {
        return kernel.journalsFor(operation) + " journals, " + kernel.movementsFor(operation) + " movements";
    }

    @Test
    void aDepositRetriedAfterTheRestoreIsNotAppliedAgain() {
        UUID wallet = kernel.fundedWallet("100.00");
        String idempotencyKey = key();
        Supplier<Response> deposit = () -> kernel.deposit(wallet, "25.00", idempotencyKey);
        Response first = acceptedThenForgotten(deposit);
        String before = effects(first.id("operationId"));

        Response retried = succeeded(deposit.get());

        assertThat(retried.id("operationId")).isEqualTo(first.id("operationId"));
        assertThat(retried.id("journalId")).isEqualTo(first.id("journalId"));
        assertThat(effects(first.id("operationId"))).isEqualTo(before);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
    }

    @Test
    void aReservationRetriedAfterTheRestoreHoldsTheStakeOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        String idempotencyKey = key();
        Supplier<Response> reserve = () -> kernel.reserve(CASINO, wallet, "CASINO", "40.00", idempotencyKey);
        Response first = acceptedThenForgotten(reserve);

        Response retried = succeeded(reserve.get());

        assertThat(retried.id("operationId")).isEqualTo(first.id("operationId"));
        assertThat(retried.id("reservationId")).isEqualTo(first.id("reservationId"));
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
    }

    /** The win is forgotten, and a different decision about the same stake arrives. */
    @Test
    void aForgottenWinCannotBeFollowedByASecondSettlement() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        acceptedThenForgotten(() -> kernel.win(CASINO, reservation, "90.00", key()));

        Response loss = pending(kernel.loss(CASINO, reservation, "40.00", key()));

        assertThat(loss.body().get("recoveryBlocked").asBoolean()).isTrue();
        assertThat(kernel.journalsFor(loss.id("operationId"))).isZero();
        assertThat(kernel.count("ledger", "SELECT count(*) FROM journal WHERE reservation_id = ?", reservation))
                .isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("150.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("150.00");
    }

    /**
     * The win was journaled but not yet applied to the Wallet when Transactions forgot it. A release
     * of the same stake would contradict the journal, so the Wallet must refuse it.
     */
    @Test
    void aForgottenJournaledWinCannotBeFollowedByARelease() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        kernel.walletLink.inject(FaultProxy.Mode.NOT_DELIVERED, "/capture");
        UUID win = pending(kernel.win(CASINO, reservation, "90.00", key())).id("operationId");
        assertThat(kernel.journalsFor(win)).isOne();
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.walletLink.heal();
        kernel.startTransactions();

        Response cancel = pending(kernel.cancel(CASINO, reservation, key()));

        assertThat(cancel.body().get("recoveryBlocked").asBoolean()).isTrue();
        assertThat(kernel.movementsFor(cancel.id("operationId"))).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(kernel.count(
                        "wallet", "SELECT count(*) FROM fund_hold WHERE hold_id = ? AND state = 'ACTIVE'", reservation))
                .isOne();
    }

    /** The release happened and was forgotten: a win for the same stake must not be journaled. */
    @Test
    void aForgottenCancellationCannotBeFollowedByAJournaledWin() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        acceptedThenForgotten(() -> kernel.cancel(CASINO, reservation, key()));

        Response win = pending(kernel.win(CASINO, reservation, "90.00", key()));

        assertThat(win.body().get("recoveryBlocked").asBoolean()).isTrue();
        assertThat(kernel.journalsFor(win.id("operationId"))).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("100.00");
    }

    @Test
    void aRetryWithAnotherPayloadNeverSucceedsAndMovesNothing() {
        UUID wallet = kernel.fundedWallet("100.00");
        String idempotencyKey = key();
        UUID operation = acceptedThenForgotten(() -> kernel.deposit(wallet, "25.00", idempotencyKey))
                .id("operationId");
        String before = effects(operation);

        Response altered = pending(kernel.deposit(wallet, "26.00", idempotencyKey));

        assertThat(altered.id("operationId")).isEqualTo(operation);
        assertThat(altered.body().get("recoveryBlocked").asBoolean()).isTrue();
        assertThat(effects(operation)).isEqualTo(before);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(kernel.ledgerPosition(wallet)).isEqualTo("125.00");
    }
}
