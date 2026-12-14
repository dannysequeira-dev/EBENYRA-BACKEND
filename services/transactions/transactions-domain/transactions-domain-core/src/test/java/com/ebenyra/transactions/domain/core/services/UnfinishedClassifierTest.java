package com.ebenyra.transactions.domain.core.services;

import static com.ebenyra.transactions.domain.core.valueobjects.Step.DONE;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.LEDGER_POST;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.LEDGER_REVERSE;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_BIND;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_CAPTURE;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_CREDIT;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_HOLD;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_RELEASE;
import static com.ebenyra.transactions.domain.core.valueobjects.Step.WALLET_VERIFY;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.COMPETING_DECISION;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.CONFIRMED;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.DEFINITIVE_REFUSAL;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.IDENTITY_CONFLICT;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.LEGACY;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.QUARANTINED;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.RECOVERY_BLOCKED;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.REFUSAL_AFTER_EFFECT;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.UNCERTAIN;
import static com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification.UNDISPATCHED;
import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.valueobjects.ConfirmedStep;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedResolution;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The state table of ADR-024 for every operation type and every owner answer, without a framework, a database or
 * a network. The owner is a map: a step that the classifier asks for and that the map does not hold fails the test, so
 * the table also says which steps are read.
 */
class UnfinishedClassifierTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID JOURNAL = UUID.randomUUID();

    private static OwnerAnswer applied() {
        return new OwnerAnswer.Confirmed("movement", null);
    }

    private static OwnerAnswer journal() {
        return new OwnerAnswer.Confirmed(JOURNAL.toString(), JOURNAL);
    }

    private static OwnerAnswer denied(String reason) {
        return new OwnerAnswer.Denied(reason);
    }

    private static final OwnerAnswer MISSING = new OwnerAnswer.NotFound();
    private static final OwnerAnswer MISMATCH = new OwnerAnswer.Mismatch();
    private static final OwnerAnswer UNRECORDED = new OwnerAnswer.Unrecorded();
    private static final OwnerAnswer SILENT = new OwnerAnswer.Unavailable("NO_RESPONSE");

    private static MoneyOperation operation(OperationType type, Step step, int attempts, long credit, long capture) {
        UUID reservation = type == OperationType.DEPOSIT ? null : UUID.randomUUID();
        return new MoneyOperation(
                UUID.randomUUID(),
                SCOPE,
                "caller",
                type,
                "key",
                "a".repeat(64),
                UUID.randomUUID(),
                reservation,
                type == OperationType.REVERSE ? UUID.randomUUID() : null,
                type == OperationType.REVERSE ? UUID.randomUUID() : null,
                null,
                CurrencyUnit.XTS,
                1000,
                capture,
                credit,
                step == WALLET_CAPTURE || step == WALLET_CREDIT || step == WALLET_RELEASE ? JOURNAL : null,
                step,
                OperationStatus.PENDING,
                null,
                false,
                attempts,
                1);
    }

    private static MoneyOperation operation(OperationType type, Step step) {
        return operation(type, step, 0, 0, 0);
    }

    /** The asked steps, in the order they were asked. */
    private record Run(UnfinishedResolution resolution, List<Step> asked) {}

    private static Run classify(MoneyOperation operation, Map<Step, OwnerAnswer> owners) {
        return classify(new OperationUnderResolution(operation, false, false), owners);
    }

    private static Run classify(OperationUnderResolution subject, Map<Step, OwnerAnswer> owners) {
        List<Step> asked = new ArrayList<>();
        UnfinishedResolution resolution = UnfinishedClassifier.classify(subject, step -> {
            assertThat(owners).as("the classifier asked for " + step).containsKey(step);
            assertThat(asked).as("asked twice for " + step).doesNotContain(step);
            asked.add(step);
            return owners.get(step);
        });
        return new Run(resolution, asked);
    }

    private static Map<Step, OwnerAnswer> owners(Object... pairs) {
        Map<Step, OwnerAnswer> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((Step) pairs[i], (OwnerAnswer) pairs[i + 1]);
        }
        return map;
    }

    private static List<Step> confirmedSteps(UnfinishedResolution resolution) {
        return resolution.confirmed().stream().map(ConfirmedStep::step).toList();
    }

    // ---- deposit ----

    @Test
    void aDepositConfirmedByTheWalletCreditIsFinishedAndTheVerificationIsConfirmedByALaterStep() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, WALLET_VERIFY);

        Run run = classify(operation, owners(LEDGER_POST, journal(), WALLET_CREDIT, applied()));

        assertThat(run.resolution().classification()).isEqualTo(CONFIRMED);
        assertThat(confirmedSteps(run.resolution())).containsExactly(WALLET_VERIFY, LEDGER_POST, WALLET_CREDIT);
        assertThat(run.resolution().confirmed().get(0).reference())
                .isEqualTo(operation.walletId().toString());
        assertThat(run.resolution().confirmed().get(1).journalId()).isEqualTo(JOURNAL);
        assertThat(run.resolution().after()).isEqualTo(DONE);
        assertThat(run.resolution().finishes()).isTrue();
        // The verification is a read: no owner is asked for it.
        assertThat(run.asked()).containsExactly(LEDGER_POST, WALLET_CREDIT);
    }

    @Test
    void theHalfDoneDepositIsAdvancedToTheCreditAndEscalatedThereBecauseTheWalletHoldsNothing() {
        // The Ledger holds the journal, the Wallet holds no credit: the drill's half-done deposit.
        Run run = classify(
                operation(OperationType.DEPOSIT, LEDGER_POST), owners(LEDGER_POST, journal(), WALLET_CREDIT, MISSING));

        assertThat(run.resolution().classification()).isEqualTo(UNDISPATCHED);
        assertThat(confirmedSteps(run.resolution())).containsExactly(LEDGER_POST);
        assertThat(run.resolution().after()).isEqualTo(WALLET_CREDIT);
        assertThat(run.resolution().stop()).isEqualTo(WALLET_CREDIT);
        assertThat(run.resolution().finishes()).isFalse();
    }

    @Test
    void aDepositWhoseJournalIsAbsentIsNeverRejectedOrSent() {
        Run unattempted = classify(operation(OperationType.DEPOSIT, WALLET_VERIFY), owners(LEDGER_POST, MISSING));
        Run attempted = classify(operation(OperationType.DEPOSIT, LEDGER_POST, 2, 0, 0), owners(LEDGER_POST, MISSING));

        assertThat(unattempted.resolution().classification()).isEqualTo(UNDISPATCHED);
        assertThat(unattempted.resolution().confirmed()).isEmpty();
        assertThat(unattempted.resolution().after()).isEqualTo(WALLET_VERIFY);
        // The absence of a receipt is no proof that the effect did not happen when the record shows an attempt.
        assertThat(attempted.resolution().classification()).isEqualTo(MISSING_RECEIPT_UNCERTAIN);
        assertThat(attempted.resolution().rejects()).isFalse();
    }

    @Test
    void everyOwnerAnswerAtTheCreditStepHasItsClass() {
        MoneyOperation fresh = operation(OperationType.DEPOSIT, WALLET_CREDIT);
        MoneyOperation tried = operation(OperationType.DEPOSIT, WALLET_CREDIT, 1, 0, 0);

        assertThat(only(fresh, WALLET_CREDIT, applied())).isEqualTo(CONFIRMED);
        assertThat(only(fresh, WALLET_CREDIT, denied("X"))).isEqualTo(REFUSAL_AFTER_EFFECT);
        assertThat(only(fresh, WALLET_CREDIT, MISSING)).isEqualTo(UNDISPATCHED);
        assertThat(only(tried, WALLET_CREDIT, MISSING)).isEqualTo(MISSING_RECEIPT_UNCERTAIN);
        assertThat(only(fresh, WALLET_CREDIT, MISMATCH)).isEqualTo(IDENTITY_CONFLICT);
        assertThat(only(fresh, WALLET_CREDIT, UNRECORDED)).isEqualTo(MISSING_RECEIPT_UNCERTAIN);
        assertThat(only(fresh, WALLET_CREDIT, SILENT)).isEqualTo(UNCERTAIN);
    }

    private static UnfinishedClassification only(MoneyOperation operation, Step step, OwnerAnswer answer) {
        return classify(operation, owners(step, answer)).resolution().classification();
    }

    // ---- reserve ----

    @Test
    void aReserveIsFinishedByTheOwnersHoldAndRejectedOnlyByAStoredRefusal() {
        MoneyOperation operation = operation(OperationType.RESERVE, WALLET_HOLD);

        assertThat(only(operation, WALLET_HOLD, applied())).isEqualTo(CONFIRMED);
        assertThat(only(operation, WALLET_HOLD, denied("INSUFFICIENT_FUNDS"))).isEqualTo(DEFINITIVE_REFUSAL);
        assertThat(only(operation, WALLET_HOLD, MISSING)).isEqualTo(UNDISPATCHED);
        assertThat(only(operation, WALLET_HOLD, MISMATCH)).isEqualTo(IDENTITY_CONFLICT);
        assertThat(only(operation, WALLET_HOLD, SILENT)).isEqualTo(UNCERTAIN);
        Run refused = classify(operation, owners(WALLET_HOLD, denied("INSUFFICIENT_FUNDS")));
        assertThat(refused.resolution().rejects()).isTrue();
        assertThat(refused.resolution().reason()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(refused.asked()).containsExactly(WALLET_HOLD);
    }

    // ---- finalize and cancel ----

    @Test
    void everyFinalizationIsConfirmedStepByStepAlongThePlan() {
        for (OperationType type :
                List.of(OperationType.FINALIZE_WIN, OperationType.FINALIZE_LOSS, OperationType.FINALIZE_PAYOUT)) {
            Run run = classify(
                    operation(type, WALLET_BIND),
                    owners(WALLET_BIND, applied(), LEDGER_POST, journal(), WALLET_CAPTURE, applied()));

            assertThat(run.resolution().classification()).as(type.name()).isEqualTo(CONFIRMED);
            assertThat(confirmedSteps(run.resolution())).containsExactly(WALLET_BIND, LEDGER_POST, WALLET_CAPTURE);
            assertThat(run.resolution().after()).isEqualTo(DONE);
        }
    }

    @Test
    void aFinalizationInterruptedAfterTheJournalIsAdvancedAndEscalatedAtTheCapture() {
        Run run = classify(
                operation(OperationType.FINALIZE_WIN, LEDGER_POST),
                owners(LEDGER_POST, journal(), WALLET_CAPTURE, MISSING));

        assertThat(run.resolution().classification()).isEqualTo(UNDISPATCHED);
        assertThat(confirmedSteps(run.resolution())).containsExactly(LEDGER_POST);
        assertThat(run.resolution().after()).isEqualTo(WALLET_CAPTURE);
        assertThat(run.resolution().stop()).isEqualTo(WALLET_CAPTURE);
    }

    @Test
    void aCaptureThatTheWalletDeniedAfterTheJournalIsARefusalAfterAnEffect() {
        MoneyOperation operation = operation(OperationType.FINALIZE_LOSS, WALLET_CAPTURE);

        assertThat(only(operation, WALLET_CAPTURE, denied("X"))).isEqualTo(REFUSAL_AFTER_EFFECT);
    }

    @Test
    void aBindingDeniedBecauseAnotherDecisionHoldsTheStakeIsACompetingDecision() {
        Run run = classify(
                operation(OperationType.FINALIZE_WIN, WALLET_BIND), owners(WALLET_BIND, denied("HOLD_DECIDED")));

        assertThat(run.resolution().classification()).isEqualTo(COMPETING_DECISION);
        assertThat(run.resolution().rejects()).isFalse();
        // Nothing else is read: the competing operation may itself be lost, so nothing is rejected silently.
        assertThat(run.asked()).containsExactly(WALLET_BIND);
    }

    @Test
    void aBindingDeniedForAnotherReasonRejectsOnlyWhenTheLedgerHoldsNothingForTheOperation() {
        MoneyOperation operation = operation(OperationType.FINALIZE_WIN, WALLET_BIND);
        Map<Step, OwnerAnswer> refused = owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE"), LEDGER_POST, MISSING);

        Run run = classify(operation, refused);

        assertThat(run.resolution().classification()).isEqualTo(DEFINITIVE_REFUSAL);
        assertThat(run.asked()).containsExactly(WALLET_BIND, LEDGER_POST);
        assertThat(classify(operation, owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE"), LEDGER_POST, journal()))
                        .resolution()
                        .classification())
                .isEqualTo(REFUSAL_AFTER_EFFECT);
        assertThat(classify(operation, owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE"), LEDGER_POST, SILENT))
                        .resolution()
                        .classification())
                .isEqualTo(UNCERTAIN);
        assertThat(classify(operation, owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE"), LEDGER_POST, MISMATCH))
                        .resolution()
                        .classification())
                .isEqualTo(IDENTITY_CONFLICT);
        assertThat(classify(operation, owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE"), LEDGER_POST, UNRECORDED))
                        .resolution()
                        .classification())
                .isEqualTo(MISSING_RECEIPT_UNCERTAIN);
    }

    @Test
    void aCancellationIsConfirmedThroughTheReleaseAndAFirstStepRefusalRejectsItWithNoLedgerToAsk() {
        Run confirmed = classify(
                operation(OperationType.CANCEL, WALLET_BIND),
                owners(WALLET_BIND, applied(), WALLET_RELEASE, applied()));
        Run refused =
                classify(operation(OperationType.CANCEL, WALLET_BIND), owners(WALLET_BIND, denied("HOLD_NOT_ACTIVE")));

        assertThat(confirmed.resolution().classification()).isEqualTo(CONFIRMED);
        assertThat(confirmedSteps(confirmed.resolution())).containsExactly(WALLET_BIND, WALLET_RELEASE);
        assertThat(refused.resolution().classification()).isEqualTo(DEFINITIVE_REFUSAL);
        assertThat(only(operation(OperationType.CANCEL, WALLET_RELEASE), WALLET_RELEASE, denied("X")))
                .isEqualTo(REFUSAL_AFTER_EFFECT);
        assertThat(only(operation(OperationType.CANCEL, WALLET_BIND), WALLET_BIND, MISSING))
                .isEqualTo(UNDISPATCHED);
    }

    @Test
    void aBindingThatTheOwnerConfirmedButWhoseJournalIsAbsentStopsAtTheJournal() {
        Run run = classify(
                operation(OperationType.FINALIZE_PAYOUT, WALLET_BIND),
                owners(WALLET_BIND, applied(), LEDGER_POST, MISSING));

        assertThat(run.resolution().classification()).isEqualTo(UNDISPATCHED);
        assertThat(confirmedSteps(run.resolution())).containsExactly(WALLET_BIND);
        assertThat(run.resolution().after()).isEqualTo(LEDGER_POST);
    }

    // ---- reverse ----

    @Test
    void aReversalThatTakesFundsBackIsConfirmedThroughHoldJournalAndCapture() {
        MoneyOperation operation = operation(OperationType.REVERSE, WALLET_HOLD, 0, 500, 200);

        Run run = classify(
                operation, owners(WALLET_HOLD, applied(), LEDGER_REVERSE, journal(), WALLET_CAPTURE, applied()));

        assertThat(run.resolution().classification()).isEqualTo(CONFIRMED);
        assertThat(confirmedSteps(run.resolution())).containsExactly(WALLET_HOLD, LEDGER_REVERSE, WALLET_CAPTURE);
    }

    @Test
    void aReversalHoldRefusedWithNoJournalIsRejectedAndWithAJournalIsNot() {
        MoneyOperation operation = operation(OperationType.REVERSE, WALLET_HOLD, 0, 500, 200);

        assertThat(classify(operation, owners(WALLET_HOLD, denied("INSUFFICIENT_FUNDS"), LEDGER_REVERSE, MISSING))
                        .resolution()
                        .classification())
                .isEqualTo(DEFINITIVE_REFUSAL);
        assertThat(classify(operation, owners(WALLET_HOLD, denied("INSUFFICIENT_FUNDS"), LEDGER_REVERSE, journal()))
                        .resolution()
                        .classification())
                .isEqualTo(REFUSAL_AFTER_EFFECT);
    }

    @Test
    void aReversalThatCreditsTheWalletAndOneThatNetsToZeroEndWhereThePlanEnds() {
        Run credit = classify(
                operation(OperationType.REVERSE, LEDGER_REVERSE, 0, 100, 300),
                owners(LEDGER_REVERSE, journal(), WALLET_CREDIT, applied()));
        Run zero = classify(
                operation(OperationType.REVERSE, LEDGER_REVERSE, 0, 300, 300), owners(LEDGER_REVERSE, journal()));

        assertThat(credit.resolution().classification()).isEqualTo(CONFIRMED);
        assertThat(confirmedSteps(credit.resolution())).containsExactly(LEDGER_REVERSE, WALLET_CREDIT);
        assertThat(zero.resolution().classification()).isEqualTo(CONFIRMED);
        assertThat(confirmedSteps(zero.resolution())).containsExactly(LEDGER_REVERSE);
        assertThat(zero.resolution().after()).isEqualTo(DONE);
    }

    @Test
    void aReversalJournaledButNotCapturedStopsAtTheCapture() {
        Run run = classify(
                operation(OperationType.REVERSE, LEDGER_REVERSE, 0, 500, 200),
                owners(LEDGER_REVERSE, journal(), WALLET_CAPTURE, SILENT));

        assertThat(run.resolution().classification()).isEqualTo(UNCERTAIN);
        assertThat(run.resolution().after()).isEqualTo(WALLET_CAPTURE);
        assertThat(confirmedSteps(run.resolution())).containsExactly(LEDGER_REVERSE);
    }

    // ---- what is never read ----

    @Test
    void aLegacyAQuarantinedAndABlockedOperationAreNeverReadFromAnOwner() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, WALLET_CREDIT);
        MoneyOperation blocked = new MoneyOperation(
                operation.id(),
                SCOPE,
                "caller",
                OperationType.DEPOSIT,
                "key",
                "a".repeat(64),
                operation.walletId(),
                null,
                null,
                null,
                null,
                CurrencyUnit.XTS,
                1000,
                0,
                0,
                JOURNAL,
                WALLET_CREDIT,
                OperationStatus.PENDING,
                null,
                true,
                0,
                1);

        Map<Step, OwnerAnswer> nothing = Map.of();
        assertThat(classify(new OperationUnderResolution(operation, true, false), nothing)
                        .resolution()
                        .classification())
                .isEqualTo(LEGACY);
        assertThat(classify(new OperationUnderResolution(operation, false, true), nothing)
                        .resolution()
                        .classification())
                .isEqualTo(QUARANTINED);
        assertThat(classify(new OperationUnderResolution(blocked, false, false), nothing)
                        .resolution()
                        .classification())
                .isEqualTo(RECOVERY_BLOCKED);
        // A legacy operation is escalated, a quarantined and a blocked one are left as they are (D4).
        assertThat(LEGACY.escalates()).isTrue();
        assertThat(QUARANTINED.escalates()).isFalse();
        assertThat(RECOVERY_BLOCKED.escalates()).isFalse();
    }

    @Test
    void theAbsenceOfAReceiptIsNeverConfirmedRejectedOrSentForAnyTypeAndStep() {
        for (OperationType type : OperationType.values()) {
            for (Step step : steps(type)) {
                MoneyOperation operation = operation(type, step, 3, 500, 200);
                Step probed = step == WALLET_VERIFY ? LEDGER_POST : step;
                Run run = classify(operation, owners(probed, MISSING));

                assertThat(run.resolution().classification())
                        .as(type + " at " + step)
                        .isIn(MISSING_RECEIPT_UNCERTAIN, UNDISPATCHED);
                assertThat(run.resolution().finishes()).as(type + " at " + step).isFalse();
                assertThat(run.resolution().rejects()).as(type + " at " + step).isFalse();
                assertThat(run.resolution().confirmed()).isEmpty();
            }
        }
    }

    private static List<Step> steps(OperationType type) {
        return switch (type) {
            case DEPOSIT -> List.of(WALLET_VERIFY, LEDGER_POST, WALLET_CREDIT);
            case RESERVE -> List.of(WALLET_HOLD);
            case FINALIZE_WIN, FINALIZE_LOSS, FINALIZE_PAYOUT -> List.of(WALLET_BIND, LEDGER_POST, WALLET_CAPTURE);
            case CANCEL -> List.of(WALLET_BIND, WALLET_RELEASE);
            case REVERSE -> List.of(WALLET_HOLD, LEDGER_REVERSE, WALLET_CAPTURE);
        };
    }

    @Test
    void theDigestBasisNamesEveryAnswerThatWasReadAndOnlyThose() {
        Run run = classify(
                operation(OperationType.DEPOSIT, WALLET_VERIFY),
                owners(LEDGER_POST, journal(), WALLET_CREDIT, MISSING));

        assertThat(run.resolution().evidence())
                .isEqualTo("LEDGER_POST=CONFIRMED:" + JOURNAL + ":" + JOURNAL + "\nWALLET_CREDIT=NOT_FOUND\n");
    }
}
