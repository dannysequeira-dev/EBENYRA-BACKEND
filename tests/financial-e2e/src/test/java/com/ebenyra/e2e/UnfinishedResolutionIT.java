package com.ebenyra.e2e;

import static com.ebenyra.e2e.Kernel.CASINO;
import static com.ebenyra.e2e.Kernel.key;
import static com.ebenyra.e2e.Kernel.pending;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.e2e.FaultProxy.Mode;
import com.ebenyra.e2e.Kernel.Balance;
import com.ebenyra.e2e.Kernel.Response;
import com.ebenyra.infrastructure.outbox.Outbox;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import com.ebenyra.transactions.domain.service.saga.UnfinishedOperationResolver;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR-024 slice H1-B, with the real Wallet, Ledger and Transactions and the stand-in control plane: operations that
 * were unfinished at the checkpoint are resolved from what the owners hold, while the kernel stays fenced. What an
 * owner confirms is recorded and finished; everything else is recorded and escalated; nothing is ever sent to an
 * owner, and ordinary intake and sagas stay refused.
 */
class UnfinishedResolutionIT {

    private Kernel kernel;
    private RestoreScenario scenario;

    @BeforeEach
    void startServices() throws IOException {
        kernel = new Kernel();
        scenario = new RestoreScenario(kernel);
    }

    @AfterEach
    void stopServices() {
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        TestControlPlane.shared().reachable(true);
        scenario.reopen();
        kernel.close();
    }

    /** A formal incident, then the reassertion phase. The links heal only once every service is fenced. */
    private void reassertionPhase() {
        scenario.incident();
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        scenario.reasserting();
    }

    private Response reassert() {
        Response report = scenario.reassert();
        assertThat(report.status()).as(report.body().toString()).isEqualTo(200);
        return report;
    }

    private static String state(UUID operation) {
        return Databases.value(
                "transactions", "SELECT status || '/' || step FROM money_operation WHERE id = ?", operation);
    }

    private long count(String sql, Object... parameters) {
        return kernel.count("transactions", sql, parameters);
    }

    private long resolutions(UUID operation, String classification) {
        return count(
                "SELECT count(*) FROM restore_operation WHERE operation_id = ? AND class = ?",
                operation,
                classification);
    }

    private List<String> escalations(UUID operation) {
        return Databases.rows(
                "transactions",
                "SELECT owner || '/' || step || '/' || reason FROM recovery_escalation WHERE operation_id = ?"
                        + " ORDER BY step",
                operation);
    }

    private long standingEscalations(UUID operation) {
        return count(
                "SELECT count(*) FROM recovery_escalation e WHERE operation_id = ? AND NOT EXISTS"
                        + " (SELECT 1 FROM recovery_escalation_resolution r WHERE r.escalation_id = e.id)",
                operation);
    }

    private long events(UUID operation, String type) {
        return count("SELECT count(*) FROM outbox_event WHERE aggregate_id = ? AND event_type = ?", operation, type);
    }

    private long operations() {
        return count("SELECT count(*) FROM money_operation");
    }

    private String reservation(UUID reservation) {
        return Databases.value("transactions", "SELECT state FROM reservation WHERE reservation_id = ?", reservation);
    }

    private static boolean flag(Response report, String field) {
        return report.body().get(field).asBoolean();
    }

    private static long number(Response report, String field) {
        return report.body().get(field).asLong();
    }

    // ---- What an owner confirms is finished ----

    @Test
    void aPendingDepositWithALostWalletAcknowledgmentIsFinishedWhileTheKernelStaysFenced() throws SQLException {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        // The Wallet applied the credit and Transactions lost its record of it.
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(state(deposit)).isEqualTo("PENDING/WALLET_CREDIT");
        reassertionPhase();
        long movements = kernel.movementsFor(deposit);
        long journals = kernel.journalsFor(deposit);
        long accepted = operations();

        Response report = reassert();

        // The pass that finished the operation moved it, so a second pass checks that nothing is left: the report
        // is that of the last pass, which began with nothing unfinished and ends with nothing unfinished.
        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "passes")).isGreaterThanOrEqualTo(2);
        assertThat(number(report, "inventoryCount")).isZero();
        assertThat(number(report, "examined")).isZero();
        assertThat(number(report, "unfinishedAfter")).isZero();
        assertThat(count("SELECT count(*) FROM restore_operation WHERE operation_id = ? AND pass = 1", deposit))
                .isOne();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit))
                .isEqualTo(3);
        assertThat(resolutions(deposit, "CONFIRMED")).isOne();
        assertThat(Databases.value(
                        "transactions",
                        "SELECT action || '/' || step_before || '/' || step_after FROM restore_operation"
                                + " WHERE operation_id = ?",
                        deposit))
                .isEqualTo("FINISHED/WALLET_CREDIT/DONE");
        // Exactly the normal terminal fact, once; and nothing was sent to an owner to get here.
        assertThat(events(deposit, "MoneyOperationCommitted")).isOne();
        // A fact written by recovery has the identifier that the normal path would have given it (ADR-024 D3).
        assertThat(Databases.value("transactions", "SELECT event_id FROM outbox_event WHERE aggregate_id = ?", deposit))
                .isEqualTo(Outbox.identityOf(
                                "transactions",
                                new Scope(kernel.tenant, kernel.book),
                                "MoneyOperation",
                                deposit,
                                "MoneyOperationCommitted",
                                1L)
                        .toString());
        assertThat(kernel.movementsFor(deposit)).isEqualTo(movements);
        assertThat(kernel.journalsFor(deposit)).isEqualTo(journals);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(standingEscalations(deposit)).isZero();

        // The kernel stays fenced: ordinary intake is refused and no operation was created.
        assertThat(Databases.value("transactions", "SELECT phase FROM recovery_gate"))
                .isEqualTo("REASSERTING");
        Response intake = kernel.deposit(wallet, "1.00", key());
        assertThat(intake.status()).isEqualTo(503);
        assertThat(intake.text("code")).isEqualTo("RECOVERY_IN_PROGRESS");
        assertThat(operations()).isEqualTo(accepted);

        // The database keeps the record: it is append only, and only RESOLVE and the reassertion phase admit it.
        assertThatThrownBy(() ->
                        admitted("RESOLVE:REASSERTING", "UPDATE restore_operation SET step_after = 'DONE' WHERE true"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> admitted("RESOLVE:REASSERTING", "DELETE FROM restore_operation"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> admitted("RESOLVE:REASSERTING", "TRUNCATE restore_operation"))
                .hasMessageContaining("append-only");
    }

    @Test
    void aSecondReassertionAfterTheResolutionChangesNothingAndStatesNothingNew() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        reassertionPhase();
        reassert();
        long receipts = count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit);
        long committed = events(deposit, "MoneyOperationCommitted");

        Response again = reassert();

        assertThat(flag(again, "settled")).isTrue();
        assertThat(number(again, "inventoryCount")).isZero();
        assertThat(number(again, "examined")).isZero();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit))
                .isEqualTo(receipts);
        assertThat(events(deposit, "MoneyOperationCommitted")).isEqualTo(committed);
        assertThat(resolutions(deposit, "CONFIRMED")).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(count("SELECT count(*) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                .isEqualTo(count("SELECT max(pass) FROM restore_pass WHERE incident_id = ?", scenario.incident));
    }

    @Test
    void aPendingReserveWhoseHoldTheWalletKeepsIsFinishedAndTheStakeStaysHeld() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/holds");
        Response accepted = pending(kernel.reserve(CASINO, wallet, "CASINO", "40.00", key()));
        UUID reserve = accepted.id("operationId");
        UUID reservation = accepted.id("reservationId");
        assertThat(reservation(reservation)).isEqualTo("RESERVE_PENDING");
        reassertionPhase();

        Response report = reassert();

        assertThat(flag(report, "settled")).isTrue();
        assertThat(state(reserve)).isEqualTo("SUCCEEDED/DONE");
        assertThat(reservation(reservation)).isEqualTo("RESERVED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isOne();
        assertThat(events(reserve, "MoneyOperationCommitted")).isOne();
    }

    @Test
    void anInterruptedFinalizationIsFinishedFromTheWalletsReceipt() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/capture");
        UUID win = pending(kernel.win(CASINO, reservation, "90.00", key())).id("operationId");
        assertThat(kernel.journalsFor(win)).isOne();
        assertThat(state(win)).isEqualTo("PENDING/WALLET_CAPTURE");
        reassertionPhase();
        long movements = kernel.movementsFor(win);

        Response report = reassert();

        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isZero();
        assertThat(state(win)).isEqualTo("SUCCEEDED/DONE");
        assertThat(reservation(reservation)).isEqualTo("SETTLED_WIN");
        assertThat(kernel.journalsFor(win)).isOne();
        // The Wallet applied the capture before the checkpoint was lost: nothing was sent to apply it again.
        assertThat(kernel.movementsFor(win)).isEqualTo(movements).isPositive();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("150.00", "0.00"));
        assertThat(events(win, "MoneyOperationCommitted")).isOne();
        assertThat(resolutions(win, "CONFIRMED")).isOne();
    }

    @Test
    void anInterruptedCancellationIsFinishedFromTheWalletsReceiptAndTheStakeIsVoided() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "30.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/release");
        UUID cancel = pending(kernel.cancel(CASINO, reservation, key())).id("operationId");
        assertThat(state(cancel)).isEqualTo("PENDING/WALLET_RELEASE");
        reassertionPhase();

        Response report = reassert();

        assertThat(flag(report, "settled")).isTrue();
        assertThat(state(cancel)).isEqualTo("SUCCEEDED/DONE");
        assertThat(reservation(reservation)).isEqualTo("VOIDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
        assertThat(events(cancel, "MoneyOperationCommitted")).isOne();
        assertThat(resolutions(cancel, "CONFIRMED")).isOne();
    }

    @Test
    void aFinalizationWhoseBindingIsConfirmedButWhoseJournalIsAbsentAdvancesToTheJournalAndIsEscalatedThere() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/binding");
        UUID win = pending(kernel.win(CASINO, reservation, "90.00", key())).id("operationId");
        MoneyOperations stored = kernel.transactions.getBean(MoneyOperations.class);
        MoneyOperation lateSaga = stored.require(win);
        reassertionPhase();

        Response report = reassert();

        // The binding is a fact at the Wallet and is recorded; the journal was never posted, and it is never sent.
        assertThat(state(win)).isEqualTo("PENDING/LEDGER_POST");
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ? AND step = 'WALLET_BIND'", win))
                .isOne();
        assertThat(kernel.journalsFor(win)).isZero();
        assertThat(escalations(win)).containsExactly("ledger/LEDGER_POST/UNFINISHED_UNDISPATCHED");
        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isOne();
        assertThat(reservation(reservation)).isEqualTo("FINALIZE_PENDING");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        assertThat(events(win, "MoneyOperationCommitted")).isZero();

        // A saga that was running before the fence records late and loses: the resolution moved the operation on,
        // and took the lease epoch beyond the one that the saga holds.
        UnitOfWork transaction = kernel.transactions.getBean(UnitOfWork.class);
        boolean recorded = transaction.admittedCall(
                AdmissionMode.RECORD, () -> stored.advance(lateSaga, Step.LEDGER_POST, null, Duration.ofSeconds(5)));
        assertThat(recorded).isFalse();
        assertThat(state(win)).isEqualTo("PENDING/LEDGER_POST");
        assertThat(count("SELECT lease_epoch FROM money_operation WHERE id = ?", win))
                .isGreaterThan(lateSaga.leaseEpoch());

        // Sagas stay refused while fenced: nothing moves it on, however long the owners are healthy.
        RestoreScenario.pause(1_500);
        assertThat(state(win)).isEqualTo("PENDING/LEDGER_POST");
        assertThat(kernel.journalsFor(win)).isZero();
    }

    // ---- Everything else is escalated, never sent ----

    @Test
    void anOwnerRestoredTogetherWithTransactionsHoldsNoReceiptSoTheOperationIsEscalatedAndNothingIsSent() {
        UUID wallet = kernel.fundedWallet("100.00");
        Databases.dump("wallet");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/holds");
        Response accepted = pending(kernel.reserve(CASINO, wallet, "CASINO", "40.00", key()));
        UUID reserve = accepted.id("operationId");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        scenario.incident();
        kernel.walletLink.heal();
        Databases.dropAndRestore("wallet");
        scenario.awaitWallet();
        scenario.reasserting();
        // The Wallet is back at a point before the hold.
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));

        Response report = reassert();

        // The restored record shows that Transactions attempted the hold; the absence of a receipt proves nothing.
        assertThat(state(reserve)).isEqualTo("PENDING/WALLET_HOLD");
        assertThat(resolutions(reserve, "MISSING_RECEIPT_UNCERTAIN")).isPositive();
        assertThat(escalations(reserve)).containsExactly("wallet/WALLET_HOLD/UNFINISHED_MISSING_RECEIPT_UNCERTAIN");
        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isOne();
        assertThat(report.body().get("escalations").asInt()).isPositive();
        // Neither the hold nor a rejection was sent: the Wallet still holds nothing and the stake is undecided.
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("100.00", "0.00"));
        assertThat(kernel.count("wallet", "SELECT count(*) FROM fund_hold WHERE wallet_id = ?", wallet))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM reservation WHERE reservation_id = ? AND state = 'RESERVE_PENDING'",
                        accepted.id("reservationId")))
                .isOne();
        assertThat(events(reserve, "MoneyOperationRejected")).isZero();
        // The escalation was stated to the control plane.
        String stated = TestControlPlane.shared().evidenceStatements().stream()
                .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                .filter(text -> text.contains("ebenyra-recovery-escalation/1") && text.contains(reserve.toString()))
                .findFirst()
                .orElse("");
        assertThat(stated).contains("UNFINISHED_MISSING_RECEIPT_UNCERTAIN");
    }

    @Test
    void aDecisionThatTheWalletDeniedBecauseAnotherDecisionHoldsTheStakeIsACompetingDecisionAndIsEscalated() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = kernel.reserved(wallet, "40.00");
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.startTransactions();
        Kernel.succeeded(kernel.win(CASINO, reservation, "90.00", key()));
        kernel.transactions.close();
        // Transactions forgets the win, which the Wallet and the Ledger hold. A different decision arrives, and the
        // Wallet stores its denial; the answer is lost on the way back.
        Databases.dropAndRestore("transactions");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/binding");
        kernel.startTransactions();
        UUID loss = pending(kernel.loss(CASINO, reservation, "40.00", key())).id("operationId");
        reassertionPhase();

        Response report = reassert();

        assertThat(state(loss)).isEqualTo("PENDING/WALLET_BIND");
        assertThat(resolutions(loss, "COMPETING_DECISION")).isPositive();
        assertThat(escalations(loss)).containsExactly("wallet/WALLET_BIND/UNFINISHED_COMPETING_DECISION");
        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isOne();
        // Not rejected silently: the competing operation may itself be lost.
        assertThat(events(loss, "MoneyOperationRejected")).isZero();
        assertThat(kernel.journalsFor(loss)).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("150.00", "0.00"));
    }

    @Test
    void anOwnerThatCannotBeReadKeepsThePassUnsettledWithoutEscalatingAndAnotherPassFinishesTheOperation() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        scenario.incident();
        kernel.walletLink.inject(Mode.NOT_DELIVERED, ":WALLET_CREDIT");
        scenario.reasserting();

        Response unreadable = reassert();

        assertThat(flag(unreadable, "settled")).isFalse();
        assertThat(number(unreadable, "inventoryCount")).isOne();
        assertThat(number(unreadable, "examined")).isOne();
        assertThat(number(unreadable, "unfinishedAfter")).isOne();
        assertThat(unreadable.body().get("escalations").asInt()).isZero();
        assertThat(state(deposit)).isEqualTo("PENDING/WALLET_CREDIT");
        assertThat(resolutions(deposit, "UNCERTAIN")).isPositive();
        assertThat(count(
                        "SELECT count(*) FROM restore_operation WHERE operation_id = ? AND action <> 'RETRY'", deposit))
                .isZero();
        assertThat(standingEscalations(deposit)).isZero();

        kernel.walletLink.heal();
        Response healed = reassert();

        assertThat(flag(healed, "settled")).isTrue();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(events(deposit, "MoneyOperationCommitted")).isOne();
    }

    // ---- The compare-and-set, the restart and the database gate ----

    private UnfinishedOperationResolver resolverReading(OwnerReceipts receipts) {
        var context = kernel.transactions;
        return new UnfinishedOperationResolver(
                context.getBean(MoneyOperations.class),
                context.getBean(Reservations.class),
                context.getBean(OperationEvents.class),
                receipts,
                context.getBean(RestoreRecords.class),
                context.getBean(MoneyMetrics.class),
                context.getBean(UnitOfWork.class));
    }

    @Test
    void aSagaThatRecordsBetweenTheReadAndTheWriteMakesTheResolutionLoseAndNothingIsKept() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        reassertionPhase();
        MoneyOperations stored = kernel.transactions.getBean(MoneyOperations.class);
        UnitOfWork transaction = kernel.transactions.getBean(UnitOfWork.class);
        OwnerReceipts real = kernel.transactions.getBean(OwnerReceipts.class);
        OwnerReceipts interfering = (operation, step) -> {
            OwnerAnswer answer = real.read(operation, step);
            // The late saga records an attempt of the very step that the resolution has just read.
            transaction.admittedRun(
                    AdmissionMode.RECORD, () -> stored.defer(operation, "LATE_SAGA", Duration.ofMillis(10)));
            return answer;
        };
        UUID incident = scenario.incident;
        int pass = kernel.transactions.getBean(RestoreRecords.class).nextPass(incident);
        long epoch = kernel.transactions.getBean(AdmissionGate.class).currentEpoch();

        UnfinishedOperationResolver.Result lost = resolverReading(interfering).resolve(incident, epoch, pass, null);

        assertThat(lost.inventory()).isOne();
        assertThat(lost.examined()).isZero();
        assertThat(lost.complete()).isFalse();
        assertThat(state(deposit)).isEqualTo("PENDING/WALLET_CREDIT");
        assertThat(count("SELECT count(*) FROM restore_operation WHERE operation_id = ?", deposit))
                .isZero();
        assertThat(events(deposit, "MoneyOperationCommitted")).isZero();
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit))
                .isEqualTo(2);

        // The next pass reads the operation as it now stands and finishes it.
        Response report = reassert();
        assertThat(flag(report, "settled")).isTrue();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
    }

    @Test
    void aReassertionThatStoppedAfterExaminingOperationsResumesWithTheNextPassAndFinishesOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        reassertionPhase();
        UUID incident = scenario.incident;
        RestoreRecords records = kernel.transactions.getBean(RestoreRecords.class);
        long epoch = kernel.transactions.getBean(AdmissionGate.class).currentEpoch();
        int interrupted = records.nextPass(incident);
        // The pass examined and finished the operation, and Transactions stopped before it kept the pass itself.
        UnfinishedOperationResolver.Result result = resolverReading(kernel.transactions.getBean(OwnerReceipts.class))
                .resolve(incident, epoch, interrupted, null);
        assertThat(result.ended()).containsExactly(deposit);
        assertThat(count("SELECT count(*) FROM restore_pass WHERE incident_id = ?", incident))
                .isZero();
        kernel.transactions.close();
        kernel.startTransactions();
        RestoreScenario.pause(1_500);

        Response resumed = reassert();

        assertThat(flag(resumed, "settled")).isTrue();
        assertThat(count("SELECT min(pass) FROM restore_pass WHERE incident_id = ?", incident))
                .isEqualTo(interrupted + 1L);
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(events(deposit, "MoneyOperationCommitted")).isOne();
        assertThat(resolutions(deposit, "CONFIRMED")).isOne();
        assertThat(kernel.movementsFor(deposit)).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
    }

    // ---- Withdrawals: a reserve and a payout confirmation ----

    private UUID withdrawalReservation(UUID wallet, String amount) {
        return Kernel.succeeded(kernel.reserve(Kernel.CASHIER, wallet, "CASHIER_WITHDRAWAL", amount, key()))
                .id("reservationId");
    }

    @Test
    void aPendingWithdrawalWhoseCaptureTheWalletAppliedIsFinishedAndTheMoneyLeavesOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = withdrawalReservation(wallet, "40.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/capture");
        UUID payout = pending(kernel.payout(reservation, key())).id("operationId");
        assertThat(state(payout)).isEqualTo("PENDING/WALLET_CAPTURE");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "0.00"));
        reassertionPhase();
        long movements = kernel.movementsFor(payout);
        long journals = kernel.journalsFor(payout);

        Response report = reassert();

        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isZero();
        assertThat(state(payout)).isEqualTo("SUCCEEDED/DONE");
        assertThat(reservation(reservation)).isEqualTo("SETTLED_PAYOUT");
        assertThat(resolutions(payout, "CONFIRMED")).isOne();
        assertThat(events(payout, "MoneyOperationCommitted")).isOne();
        // Nothing was sent to an owner: the one journal and the one capture are the ones from before the fence.
        assertThat(kernel.journalsFor(payout)).isEqualTo(journals).isOne();
        assertThat(kernel.movementsFor(payout)).isEqualTo(movements).isPositive();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "0.00"));
        assertThat(standingEscalations(payout)).isZero();
    }

    @Test
    void aWithdrawalThatTheLedgerJournaledAndTheWalletNeverCapturedIsEscalatedAtTheCaptureAndNothingIsSent() {
        UUID wallet = kernel.fundedWallet("100.00");
        UUID reservation = withdrawalReservation(wallet, "40.00");
        kernel.ledgerLink.inject(Mode.RESPONSE_LOST, "/journals");
        UUID payout = pending(kernel.payout(reservation, key())).id("operationId");
        // The Ledger journaled the payout and Transactions lost the answer: the Wallet holds the binding only.
        assertThat(kernel.journalsFor(payout)).isOne();
        assertThat(state(payout)).isEqualTo("PENDING/LEDGER_POST");
        reassertionPhase();

        Response report = reassert();

        // The journal is a fact at the Ledger and is recorded. The capture is never sent, so the operation stays
        // unfinished at the capture and a person must decide it.
        assertThat(state(payout)).isEqualTo("PENDING/WALLET_CAPTURE");
        assertThat(escalations(payout)).hasSize(1);
        assertThat(escalations(payout).getFirst()).startsWith("wallet/WALLET_CAPTURE/UNFINISHED_");
        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isOne();
        assertThat(standingEscalations(payout)).isOne();
        assertThat(reservation(reservation)).isEqualTo("FINALIZE_PENDING");
        assertThat(events(payout, "MoneyOperationCommitted")).isZero();
        assertThat(kernel.journalsFor(payout)).isOne();
        assertThat(kernel.movementsFor(payout)).isZero();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("60.00", "40.00"));
        RestoreScenario.pause(1_500);
        assertThat(state(payout)).isEqualTo("PENDING/WALLET_CAPTURE");
        assertThat(kernel.movementsFor(payout)).isZero();
    }

    // ---- A lost Ledger acknowledgment, in a checkpoint, and repeated restores of it ----

    /**
     * Transactions is checkpointed while a deposit is pending (the Ledger journaled it, Transactions lost the answer),
     * the deposit then completes, and Transactions is restored to the checkpoint: the owners hold the journal and the
     * credit, the restored record holds neither.
     */
    @Test
    void aLostLedgerAcknowledgmentInTheCheckpointIsConfirmedFromTheJournalAndTheCreditAndTheDepositFinishesOnce() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.ledgerLink.inject(Mode.RESPONSE_LOST, "/journals");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        assertThat(kernel.journalsFor(deposit)).isOne();
        assertThat(state(deposit)).isEqualTo("PENDING/LEDGER_POST");
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.ledgerLink.heal();
        kernel.startTransactions();
        kernel.awaitStatus(Kernel.CASHIER, deposit, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        scenario.incident();
        kernel.transactions.close();
        Databases.dropAndRestore("transactions");
        kernel.startTransactions();
        assertThat(state(deposit)).isEqualTo("PENDING/LEDGER_POST");
        scenario.reasserting();

        Response report = reassert();

        assertThat(flag(report, "settled")).isTrue();
        assertThat(number(report, "unfinishedAfter")).isZero();
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(Databases.value(
                        "transactions",
                        "SELECT class || '/' || action || '/' || step_before || '/' || step_after"
                                + " FROM restore_operation WHERE operation_id = ?",
                        deposit))
                .isEqualTo("CONFIRMED/FINISHED/LEDGER_POST/DONE");
        assertThat(events(deposit, "MoneyOperationCommitted")).isOne();
        assertThat(kernel.journalsFor(deposit)).isOne();
        assertThat(kernel.movementsFor(deposit)).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        assertThat(standingEscalations(deposit)).isZero();
    }

    /** The same checkpoint is restored three times under one incident, and reasserted three times. */
    @Test
    void theSameCheckpointRestoredRepeatedlyAndReassertedRepeatedlyFinishesTheDepositOnceWithNoDuplicateEffect() {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.NOT_DELIVERED, "/credits");
        UUID deposit = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        assertThat(kernel.journalsFor(deposit)).isOne();
        kernel.transactions.close();
        Databases.dump("transactions");
        kernel.walletLink.heal();
        kernel.startTransactions();
        kernel.awaitStatus(Kernel.CASHIER, deposit, "SUCCEEDED");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        scenario.incident();
        for (int restore = 1; restore <= 3; restore++) {
            kernel.transactions.close();
            if (restore < 3) {
                Databases.restoreKeepingTheDump("transactions");
            } else {
                Databases.dropAndRestore("transactions");
            }
            kernel.startTransactions();
            // Every restore returns the record to the checkpoint, where the deposit is pending again.
            assertThat(state(deposit)).as("after restore %s", restore).isEqualTo("PENDING/WALLET_CREDIT");
            assertThat(events(deposit, "MoneyOperationCommitted")).isZero();
        }
        scenario.reasserting();

        Response first = reassert();
        Response second = reassert();
        Response third = reassert();

        for (Response report : List.of(first, second, third)) {
            assertThat(flag(report, "settled")).isTrue();
            assertThat(number(report, "unfinishedAfter")).isZero();
        }
        assertThat(state(deposit)).isEqualTo("SUCCEEDED/DONE");
        assertThat(resolutions(deposit, "CONFIRMED")).isOne();
        assertThat(count("SELECT count(*) FROM restore_operation WHERE operation_id = ?", deposit))
                .isOne();
        assertThat(events(deposit, "MoneyOperationCommitted")).isOne();
        assertThat(count("SELECT count(*) FROM step_receipt WHERE operation_id = ?", deposit))
                .isEqualTo(3);
        assertThat(kernel.journalsFor(deposit)).isOne();
        assertThat(kernel.movementsFor(deposit)).isOne();
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("125.00", "0.00"));
        kernel.assertReconciled(wallet);
        assertThat(standingEscalations(deposit)).isZero();
    }

    // ---- A process that is killed in the middle of a reassertion pass ----

    private static final String[] PATIENT_PROCESS = {
        "--ebenyra.downstream.read-timeout=300s",
        "--ebenyra.recovery.lease=700s",
        "--spring.datasource.hikari.data-source-properties.options=-c lock_timeout=120000"
                + " -c statement_timeout=150000 -c transaction_timeout=150000"
    };

    /** Waits until the Transactions that is running holds a lease of the reassertion phase and answers a reassertion. */
    private void awaitReassertionReady() {
        Kernel.await(
                () -> kernel.post(
                                kernel.transactionsUri(),
                                Kernel.RESTORE_OPERATOR,
                                "/v1/money/restore/reassertions",
                                kernel.body("incidentId", UUID.randomUUID()))
                        .status(),
                status -> status != 503);
    }

    private void sendReassertionAndAbandon() {
        CompletableFuture.supplyAsync(this::reassertOnce).exceptionally(lost -> null);
    }

    private Response reassertOnce() {
        return scenario.reassert();
    }

    @Test
    void aTransactionsProcessKilledTwiceInTheMiddleOfAReassertionPassIsReplacedAndEveryOperationEndsOnce()
            throws SQLException {
        UUID wallet = kernel.fundedWallet("100.00");
        kernel.walletLink.inject(Mode.RESPONSE_LOST, "/credits");
        UUID first = pending(kernel.deposit(wallet, "25.00", key())).id("operationId");
        UUID second = pending(kernel.deposit(wallet, "10.00", key())).id("operationId");
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("135.00", "0.00"));
        scenario.incident();
        kernel.walletLink.heal();
        kernel.ledgerLink.heal();
        kernel.transactions.close();
        long movements = kernel.movementsFor(first) + kernel.movementsFor(second);

        // Kill one: the owner has answered the read of a pending deposit, the answer is held in the network, and the
        // process dies by SIGKILL before it has seen it. Nothing was written for any operation.
        try (ChildProcess process = kernel.startTransactionsChild(PATIENT_PROCESS)) {
            scenario.reasserting();
            awaitReassertionReady();
            FaultProxy.Hold read = kernel.walletLink.holdAfterOwnerAnswered(":WALLET_CREDIT");
            sendReassertionAndAbandon();
            read.awaitArrival();
            process.kill();
        }
        kernel.walletLink.heal();
        Databases.awaitNoBusySession("transactions");
        for (UUID operation : List.of(first, second)) {
            assertThat(state(operation)).isEqualTo("PENDING/WALLET_CREDIT");
            assertThat(count("SELECT count(*) FROM restore_operation WHERE operation_id = ?", operation))
                    .isZero();
            assertThat(events(operation, "MoneyOperationCommitted")).isZero();
        }

        // Kill two: a new process resolves and commits both operations, and dies when it is about to keep the pass.
        Databases.Lock keepingThePass = null;
        try (ChildProcess process = kernel.startTransactionsChild(PATIENT_PROCESS)) {
            awaitReassertionReady();
            keepingThePass = Databases.lock("transactions", "LOCK TABLE restore_pass IN SHARE ROW EXCLUSIVE MODE");
            sendReassertionAndAbandon();
            Databases.awaitBlockedSessions("transactions", 1);
            for (UUID operation : List.of(first, second)) {
                assertThat(state(operation)).isEqualTo("SUCCEEDED/DONE");
            }
            assertThat(count("SELECT count(*) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                    .isZero();
            process.kill();
        } finally {
            if (keepingThePass != null) {
                keepingThePass.close();
            }
        }
        Databases.awaitNoBusySession("transactions");
        long examinedBy = count("SELECT max(pass) FROM restore_operation WHERE incident_id = ?", scenario.incident);
        assertThat(examinedBy).isPositive();

        // A third process, this time in the JVM of the test, resumes: the next pass number, nothing is done twice.
        kernel.startTransactions();
        RestoreScenario.pause(1_500);
        awaitReassertionReady();
        Response resumed = reassert();

        assertThat(flag(resumed, "settled")).isTrue();
        assertThat(number(resumed, "unfinishedAfter")).isZero();
        assertThat(count("SELECT min(pass) FROM restore_pass WHERE incident_id = ?", scenario.incident))
                .isGreaterThan(examinedBy);
        for (UUID operation : List.of(first, second)) {
            assertThat(state(operation)).isEqualTo("SUCCEEDED/DONE");
            assertThat(resolutions(operation, "CONFIRMED")).isOne();
            assertThat(count("SELECT count(*) FROM restore_operation WHERE operation_id = ?", operation))
                    .isOne();
            assertThat(events(operation, "MoneyOperationCommitted")).isOne();
            assertThat(events(operation, "MoneyOperationRejected")).isZero();
            assertThat(kernel.journalsFor(operation)).isOne();
            assertThat(kernel.movementsFor(operation)).isOne();
            assertThat(standingEscalations(operation)).isZero();
        }
        assertThat(kernel.movementsFor(first) + kernel.movementsFor(second)).isEqualTo(movements);
        assertThat(kernel.balance(wallet)).isEqualTo(new Balance("135.00", "0.00"));
        kernel.assertReconciled(wallet);
    }

    private void admitted(String admission, String sql) throws SQLException {
        try (Connection connection = Kernel.connect("transactions", "transactions_owner")) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.execute("SELECT set_config('ebenyra.admission', (SELECT epoch FROM recovery_gate)::text || ':"
                        + admission + "', true)");
                statement.execute(sql);
            }
            connection.rollback();
        }
    }

    private static final String NEW_OPERATION = "INSERT INTO money_operation (id, tenant_id, book_id, caller, type,"
            + " idempotency_key, payload_hash, wallet_id, currency, amount_minor, step, status, lease_expires_at,"
            + " identity_version) VALUES (gen_random_uuid(), gen_random_uuid(), gen_random_uuid(), 'x', 'DEPOSIT',"
            + " 'k', repeat('0', 64), gen_random_uuid(), 'XTS', 1, 'WALLET_VERIFY', 'PENDING',"
            + " now() + interval '1 day', 1)";
    private static final String NEW_RESERVATION = "INSERT INTO reservation (reservation_id, tenant_id, book_id, caller,"
            + " wallet_id, product, currency, amount_minor, state) VALUES (gen_random_uuid(), gen_random_uuid(),"
            + " gen_random_uuid(), 'x', gen_random_uuid(), 'CASINO', 'XTS', 1, 'RESERVE_PENDING')";

    @Test
    void theDatabaseAdmitsResolveToUpdateTheOperationAndItsRecordsAndToCreateNothingElse() throws SQLException {
        kernel.fundedWallet("10.00");
        // Gate row OPEN: the reassertion phase is not the gate's, so RESOLVE is refused whatever the lease says.
        assertThatThrownBy(() ->
                        admitted("RESOLVE:REASSERTING", "UPDATE money_operation SET updated_at = now() WHERE false"))
                .hasMessageContaining("RECOVERY_IN_PROGRESS");
        reassertionPhase();

        for (String table : List.of(
                "UPDATE money_operation SET updated_at = now() WHERE false",
                "UPDATE reservation SET state = state WHERE false",
                "UPDATE step_receipt SET reference = reference WHERE false",
                "UPDATE outbox_event SET published_at = published_at WHERE false",
                "UPDATE restore_operation SET step_after = step_after WHERE false")) {
            admitted("RESOLVE:REASSERTING", table);
        }
        // The recovery modes that existed before no longer change an operation or the records of one.
        for (String update : List.of(
                "UPDATE money_operation SET updated_at = now() WHERE false",
                "UPDATE reservation SET state = state WHERE false",
                "UPDATE step_receipt SET reference = reference WHERE false",
                "UPDATE outbox_event SET published_at = published_at WHERE false",
                "UPDATE restore_operation SET step_after = step_after WHERE false")) {
            assertThatThrownBy(() -> admitted("REASSERT:REASSERTING", update))
                    .as(update)
                    .hasMessageContaining("may not change");
        }
        // RESOLVE creates no operation, reservation, intent decision or resume request.
        assertThatThrownBy(() -> admitted("RESOLVE:REASSERTING", NEW_OPERATION)).hasMessageContaining("may not change");
        assertThatThrownBy(() -> admitted("RESOLVE:REASSERTING", NEW_RESERVATION))
                .hasMessageContaining("may not change");
        assertThatThrownBy(() -> admitted("RESOLVE:REASSERTING", "UPDATE intent_decision SET code = code WHERE false"))
                .hasMessageContaining("may not change");
        assertThatThrownBy(
                        () -> admitted("RESOLVE:REASSERTING", "UPDATE recovery_resume SET reason = reason WHERE false"))
                .hasMessageContaining("may not change");
        // And only while the lease itself is in the reassertion phase.
        for (String phase : List.of("OPEN", "FENCED", "RECONCILING")) {
            assertThatThrownBy(() ->
                            admitted("RESOLVE:" + phase, "UPDATE money_operation SET updated_at = now() WHERE false"))
                    .as(phase)
                    .hasMessageContaining("RECOVERY_IN_PROGRESS");
        }
    }
}
