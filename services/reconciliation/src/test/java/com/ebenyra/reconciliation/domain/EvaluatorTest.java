package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.reconciliation.domain.Evaluator.Journal;
import com.ebenyra.reconciliation.domain.Evaluator.Kind;
import com.ebenyra.reconciliation.domain.Evaluator.Movement;
import com.ebenyra.reconciliation.domain.Evaluator.Result;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EvaluatorTest {

    private static final UUID OPERATION = UUID.randomUUID();
    private static final UUID JOURNAL = UUID.randomUUID();

    private static Money xts(String amount) {
        return Money.parse(amount, CurrencyUnit.XTS);
    }

    private static Journal journal(String debit, String credit) {
        return new Journal(JOURNAL, OPERATION, xts(debit), xts(credit));
    }

    private static Movement movement(String kind, String amount) {
        return new Movement(kind, xts(amount), OPERATION, JOURNAL);
    }

    private static Result evaluate(
            String balance, List<Movement> movements, List<Journal> journals, Set<UUID> pending) {
        return Evaluator.evaluate(
                CurrencyUnit.XTS, xts(balance), xts("0"), movements, journals, new OpenOperations(pending, Set.of()));
    }

    private static List<Kind> kinds(Result result) {
        return result.findings().stream().map(Evaluator.Finding::kind).toList();
    }

    @Test
    void aMatchingDepositIsConsistent() {
        Result result = evaluate("5", List.of(movement("CREDIT", "5")), List.of(journal("0", "5")), Set.of());

        assertThat(result.findings()).isEmpty();
        assertThat(result.inFlight()).isFalse();
    }

    @Test
    void aNetDebitReversalMovesOnlyTheNet() {
        // The journal reverses a win (debit 250, credit 100); the Wallet captures 150. Starting
        // position comes from an earlier matching deposit.
        UUID funding = UUID.randomUUID();
        Result result = evaluate(
                "850",
                List.of(new Movement("CREDIT", xts("1000"), funding, funding), movement("CAPTURE", "150")),
                List.of(new Journal(funding, funding, xts("0"), xts("1000")), journal("250", "100")),
                Set.of());

        assertThat(result.findings()).isEmpty();
    }

    @Test
    void aNetZeroJournalNeedsNoMovement() {
        assertThat(evaluate("0", List.of(), List.of(journal("5", "5")), Set.of())
                        .findings())
                .isEmpty();
    }

    @Test
    void aPendingJournalIsInFlightAndNotDrift() {
        Result result = evaluate("0", List.of(), List.of(journal("0", "5")), Set.of(OPERATION));

        assertThat(result.findings()).isEmpty();
        assertThat(result.inFlight()).isTrue();
    }

    @Test
    void anUnappliedJournalOfAFinishedOperationIsDrift() {
        assertThat(kinds(evaluate("0", List.of(), List.of(journal("0", "5")), Set.of())))
                .containsExactly(Kind.JOURNAL_WITHOUT_MOVEMENT, Kind.BALANCE_MISMATCH);
    }

    @Test
    void aMovementWithoutAJournalIsDriftEvenWhileItsOperationIsPending() {
        assertThat(kinds(evaluate("5", List.of(movement("CREDIT", "5")), List.of(), Set.of(OPERATION))))
                .containsExactly(Kind.MOVEMENT_WITHOUT_JOURNAL, Kind.BALANCE_MISMATCH);
    }

    @Test
    void differentAmountsAndOperationsAreReported() {
        assertThat(kinds(evaluate("6", List.of(movement("CREDIT", "6")), List.of(journal("0", "5")), Set.of())))
                .containsExactly(Kind.AMOUNT_MISMATCH, Kind.BALANCE_MISMATCH);
        Movement foreign = new Movement("CREDIT", xts("5"), UUID.randomUUID(), JOURNAL);
        assertThat(kinds(evaluate("5", List.of(foreign), List.of(journal("0", "5")), Set.of())))
                .containsExactly(Kind.OPERATION_MISMATCH);
    }

    @Test
    void aBalanceThatDisagreesWithMatchingMovementsIsDrift() {
        assertThat(kinds(evaluate("7", List.of(movement("CREDIT", "5")), List.of(journal("0", "5")), Set.of())))
                .containsExactly(Kind.BALANCE_MISMATCH);
    }

    @Test
    void aBlockedOperationExplainsNothingSoItsUnappliedJournalIsAFinding() {
        for (Journal unapplied : List.of(journal("0", "5"), journal("5", "5"))) {
            Result result = Evaluator.evaluate(
                    CurrencyUnit.XTS,
                    xts("0"),
                    xts("0"),
                    List.of(),
                    List.of(unapplied),
                    new OpenOperations(Set.of(), Set.of(OPERATION)));

            assertThat(result.findings()).extracting(Evaluator.Finding::kind).contains(Kind.BLOCKED_UNAPPLIED_JOURNAL);
            assertThat(result.inFlight()).isFalse();
        }
    }
}
