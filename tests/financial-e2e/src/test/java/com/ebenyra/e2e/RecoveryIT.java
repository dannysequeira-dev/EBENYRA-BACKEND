package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASHIER;
import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.REVERSER;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static com.ebenyra.e2e.Kernel.succeeded;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Unknown outcomes and process loss at every remote step of every saga. */
class RecoveryIT {

    private static Kernel kernel;

    @BeforeAll
    static void startServices() throws IOException {
        kernel = new Kernel();
    }

    @AfterAll
    static void stopServices() {
        kernel.close();
    }

    @AfterEach
    void healLinks() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
    }

    private enum Link {
        WALLET,
        LEDGER
    }

    /** A saga ready to run: the call under test and the balances it must converge to. */
    private record Scenario(UUID wallet, String token, Response response, String available, String held) {}

    private record Flow(String name, Function<Runnable, Scenario> run) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final Flow DEPOSIT = new Flow("deposit", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        arm.run();
        return new Scenario(wallet, CASHIER, kernel.deposit(wallet, "25.00", key()), "1025.00", "0.00");
    });

    private static final Flow RESERVE = new Flow("reserve", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        arm.run();
        return new Scenario(
                wallet, CASINO, kernel.reserve(CASINO, wallet, "CASINO", "100.00", key()), "900.00", "100.00");
    });

    private static final Flow WIN = new Flow("win", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        arm.run();
        return new Scenario(wallet, CASINO, kernel.win(CASINO, reservation, "250.00", key()), "1150.00", "0.00");
    });

    private static final Flow LOSS = new Flow("loss", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        arm.run();
        return new Scenario(wallet, CASINO, kernel.loss(CASINO, reservation, "100.00", key()), "900.00", "0.00");
    });

    private static final Flow CANCEL = new Flow("cancel", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        arm.run();
        return new Scenario(wallet, CASINO, kernel.cancel(CASINO, reservation, key()), "1000.00", "0.00");
    });

    private static final Flow PAYOUT = new Flow("withdrawal payout", arm -> {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(CASHIER, wallet, "CASHIER_WITHDRAWAL", "100.00", key()))
                .id("reservationId");
        arm.run();
        return new Scenario(wallet, CASHIER, kernel.payout(reservation, key()), "900.00", "0.00");
    });

    private static final Flow REVERSE_WIN = new Flow("reverse win", arm -> reversal(arm, true));

    private static final Flow REVERSE_LOSS = new Flow("reverse loss", arm -> reversal(arm, false));

    private static Scenario reversal(Runnable arm, boolean won) {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = succeeded(kernel.reserve(REVERSER, wallet, "CASINO", "100.00", key()))
                .id("reservationId");
        UUID settlement = succeeded(
                        won
                                ? kernel.win(REVERSER, reservation, "250.00", key())
                                : kernel.loss(REVERSER, reservation, "100.00", key()))
                .id("operationId");
        arm.run();
        return new Scenario(wallet, REVERSER, kernel.reverse(REVERSER, settlement, key()), "1000.00", "0.00");
    }

    static Stream<Arguments> everyRemoteStep() {
        Stream<Arguments> steps = Stream.of(
                Arguments.of(DEPOSIT, Link.LEDGER, "/journals"),
                Arguments.of(DEPOSIT, Link.WALLET, "/credits"),
                Arguments.of(RESERVE, Link.WALLET, "/holds"),
                Arguments.of(WIN, Link.WALLET, "/binding"),
                Arguments.of(WIN, Link.LEDGER, "/journals"),
                Arguments.of(WIN, Link.WALLET, "/capture"),
                Arguments.of(LOSS, Link.WALLET, "/binding"),
                Arguments.of(LOSS, Link.LEDGER, "/journals"),
                Arguments.of(LOSS, Link.WALLET, "/capture"),
                Arguments.of(CANCEL, Link.WALLET, "/binding"),
                Arguments.of(CANCEL, Link.WALLET, "/release"),
                Arguments.of(PAYOUT, Link.WALLET, "/binding"),
                Arguments.of(PAYOUT, Link.LEDGER, "/journals"),
                Arguments.of(PAYOUT, Link.WALLET, "/capture"),
                Arguments.of(REVERSE_WIN, Link.WALLET, "/holds"),
                Arguments.of(REVERSE_WIN, Link.LEDGER, "/reversal"),
                Arguments.of(REVERSE_WIN, Link.WALLET, "/capture"),
                Arguments.of(REVERSE_LOSS, Link.LEDGER, "/reversal"),
                Arguments.of(REVERSE_LOSS, Link.WALLET, "/credits"));
        return steps.flatMap(step -> Stream.of(Mode.NOT_DELIVERED, Mode.RESPONSE_LOST, Mode.DUPLICATE)
                .map(mode -> Arguments.of(step.get()[0], step.get()[1], step.get()[2], mode)));
    }

    static Stream<Arguments> everyUnknownOutcome() {
        return everyRemoteStep().filter(arguments -> arguments.get()[3] != Mode.DUPLICATE);
    }

    private static FaultProxy proxy(Link link) {
        return link == Link.WALLET ? kernel.walletLink : kernel.ledgerLink;
    }

    @ParameterizedTest(name = "{0}: {1} {2} {3}")
    @MethodSource("everyRemoteStep")
    void unknownOutcomeStaysPendingAndRecoversToOneEffect(Flow flow, Link link, String path, Mode mode) {
        FaultProxy proxy = proxy(link);
        Scenario scenario = flow.run().apply(() -> proxy.inject(mode, path));

        // A duplicated command is answered at once; a lost one leaves the outcome unknown.
        UUID operation = mode == Mode.DUPLICATE
                ? succeeded(scenario.response()).id("operationId")
                : pending(scenario.response()).id("operationId");
        assertThat(proxy.injectedCount()).isPositive();
        proxy.heal();
        Response done = kernel.awaitStatus(scenario.token(), operation, "SUCCEEDED");

        assertConverged(scenario, operation, done);
    }

    private static void assertConverged(Scenario scenario, UUID operation, Response done) {
        assertThat(kernel.balance(scenario.wallet())).isEqualTo(new Balance(scenario.available(), scenario.held()));
        kernel.assertReconciled(scenario.wallet());
        assertThat(kernel.journalsFor(operation)).isLessThanOrEqualTo(1);
        assertThat(kernel.count(
                        "wallet",
                        "SELECT count(*) FROM (SELECT kind FROM wallet_movement WHERE operation_id = ?"
                                + " GROUP BY kind HAVING count(*) > 1) duplicated",
                        operation))
                .isZero();
        assertThat(done.body().get("recoveryBlocked").asBoolean()).isFalse();
    }

    /** The process dies while an outcome is unknown; a new process finishes from persisted state. */
    @ParameterizedTest(name = "restart during {0}: {1} {2} {3}")
    @MethodSource("everyUnknownOutcome")
    void restartedProcessCompletesThePersistedSaga(Flow flow, Link link, String path, Mode mode) {
        FaultProxy proxy = proxy(link);
        Scenario scenario = flow.run().apply(() -> proxy.inject(mode, path));
        UUID operation = pending(scenario.response()).id("operationId");

        kernel.transactions.close();
        proxy.heal();
        kernel.startTransactions();
        Response done = kernel.awaitStatus(scenario.token(), operation, "SUCCEEDED");

        assertConverged(scenario, operation, done);
    }

    @Test
    void anUnknownReservationCannotBeSettledOrCancelledUntilResolved() {
        UUID wallet = kernel.fundedWallet("1000.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/holds");
        Response reserve = pending(kernel.reserve(CASINO, wallet, "CASINO", "100.00", key()));

        Response early = kernel.cancel(CASINO, reserve.id("reservationId"), key());

        assertThat(early.status()).isEqualTo(409);
        assertThat(early.text("code")).isEqualTo("RESERVATION_PENDING");
        kernel.walletLink.heal();
        kernel.awaitStatus(CASINO, reserve.id("operationId"), "SUCCEEDED");
        succeeded(kernel.cancel(CASINO, reserve.id("reservationId"), key()));
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("1000.00", "0.00"));
    }

    @Test
    void aPendingDecisionCannotBeOverturnedAndReplayDoesNotDuplicateIt() {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        String winKey = key();
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        UUID win = pending(kernel.win(CASINO, reservation, "250.00", winKey)).id("operationId");

        assertThat(kernel.cancel(CASINO, reservation, key()).status()).isEqualTo(409);
        assertThat(kernel.loss(CASINO, reservation, "100.00", key()).status()).isEqualTo(409);
        assertThat(kernel.win(CASINO, reservation, "250.00", winKey).id("operationId"))
                .isEqualTo(win);
        // Nothing is released while the outcome is unknown.
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("900.00", "100.00"));

        kernel.ledgerLink.heal();
        kernel.awaitStatus(CASINO, win, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("1150.00", "0.00"));
    }

    @Test
    void aPermanentDownstreamConflictBlocksVisiblyAndNeverReportsSuccess() throws InterruptedException {
        UUID wallet = kernel.fundedWallet("1000.00");
        UUID reservation = kernel.reserved(wallet, "100.00");
        kernel.walletLink.inject(Mode.CONFLICT, "/capture");

        UUID operation =
                pending(kernel.win(CASINO, reservation, "250.00", key())).id("operationId");
        Response blocked = Kernel.await(
                () -> kernel.operation(CASINO, operation),
                r -> r.body().get("recoveryBlocked").asBoolean());
        kernel.walletLink.heal();
        Thread.sleep(Duration.ofSeconds(1));

        // Even with the link healed, a blocked operation waits for governed resolution.
        assertThat(kernel.operation(CASINO, operation).text("status")).isEqualTo("PENDING");
        assertThat(blocked.text("reservationState")).isEqualTo("FINALIZE_PENDING");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("900.00", "100.00"));
        assertThat(kernel.transactions.getBean(MoneyOperations.class).backlog().blocked())
                .isPositive();
    }

    @Test
    void aStaleLeaseHolderCannotWriteState() {
        UUID wallet = kernel.fundedWallet("1000.00");
        kernel.ledgerLink.inject(Mode.NOT_DELIVERED, "/journals");
        UUID id = pending(kernel.deposit(wallet, "5.00", key())).id("operationId");
        MoneyOperations store = kernel.transactions.getBean(MoneyOperations.class);
        MoneyOperation snapshot = store.require(id);

        // The recovery worker takes new leases while the link is down.
        MoneyOperation current = Kernel.await(() -> store.require(id), o -> o.leaseEpoch() > snapshot.leaseEpoch());

        // The store is written only inside an admitted transaction, as the saga engine does.
        UnitOfWork transaction = kernel.transactions.getBean(UnitOfWork.class);
        assertThat(transaction.admittedCall(
                        AdmissionMode.RECORD,
                        () -> store.advance(snapshot, Step.WALLET_CREDIT, UUID.randomUUID(), Duration.ofSeconds(5))))
                .isFalse();
        assertThat(transaction.admittedCall(AdmissionMode.RECORD, () -> store.reject(snapshot, "STALE")))
                .isFalse();
        assertThat(transaction.admittedCall(AdmissionMode.RECORD, () -> store.block(snapshot, "STALE")))
                .isFalse();
        assertThat(current.step()).isEqualTo(Step.LEDGER_POST);
        kernel.ledgerLink.heal();
        kernel.awaitStatus(CASHIER, id, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("1005.00", "0.00"));
    }

    @Test
    void aDownstreamOutageIsUnknownRatherThanRejected() {
        UUID wallet = kernel.fundedWallet("1000.00");
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "");

        Response reserve = pending(kernel.reserve(CASINO, wallet, "CASINO", "100.00", key()));

        assertThat(reserve.text("reason")).isNull();
        assertThat(reserve.text("reservationState")).isEqualTo("RESERVE_PENDING");
        kernel.walletLink.heal();
        kernel.awaitStatus(CASINO, reserve.id("operationId"), "SUCCEEDED");
    }
}
