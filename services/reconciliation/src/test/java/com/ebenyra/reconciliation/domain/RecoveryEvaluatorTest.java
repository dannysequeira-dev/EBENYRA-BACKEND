package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What a restore can make two databases disagree about, one check at a time. Each test starts from a
 * wallet whose three owners agree and changes exactly one thing.
 */
class RecoveryEvaluatorTest {

    private static final String INTENT = "a".repeat(64);
    private static final UUID RESERVE = UUID.randomUUID();
    private static final UUID STAKE = UUID.randomUUID();
    private static final UUID WIN = UUID.randomUUID();
    private static final UUID JOURNAL = UUID.randomUUID();

    private static Money xts(String amount) {
        return Money.parse(amount, CurrencyUnit.XTS);
    }

    /** A reservation of a stake that was won: a hold decided by the win, and one settlement journal. */
    private static final class World {
        String reservationState = "SETTLED_WIN";
        String walletStatus = "ACTIVE";
        long walletFreezeSequence;
        long recordedFreezeSequence;
        UUID decidedBy = WIN;
        String holdState = "CAPTURED";
        final List<RecordedOperation> recorded = new ArrayList<>();
        final List<WalletEvidence.Effects> effects = new ArrayList<>();
        final List<JournalFact> journals = new ArrayList<>();

        World() {
            recorded.add(new RecordedOperation(
                    RESERVE, "RESERVE", "SUCCEEDED", false, STAKE, INTENT, null, 1, Set.of("WALLET_HOLD")));
            recorded.add(new RecordedOperation(
                    WIN,
                    "FINALIZE_WIN",
                    "SUCCEEDED",
                    false,
                    STAKE,
                    INTENT,
                    JOURNAL,
                    1,
                    Set.of("WALLET_BIND", "LEDGER_POST", "WALLET_CAPTURE")));
            effects.add(new WalletEvidence.Effects(RESERVE, INTENT, Set.of("HOLD")));
            effects.add(new WalletEvidence.Effects(WIN, INTENT, Set.of("DECISION", "CAPTURE")));
            journals.add(new JournalFact(JOURNAL, WIN, INTENT, STAKE, null));
        }

        List<Evaluator.Kind> kinds() {
            RecoveryReading reading = new RecoveryReading(
                    recorded,
                    recorded,
                    new WalletEvidence(1, walletStatus, walletFreezeSequence, effects),
                    journals,
                    new WalletHolds(1, List.of(new WalletHolds.Held(STAKE, xts("10.00"), holdState, decidedBy))),
                    new Obligations(List.of(new Obligations.Reserved(STAKE, reservationState, xts("10.00"))), Set.of()),
                    recordedFreezeSequence);
            return RecoveryEvaluator.evaluate(reading).stream()
                    .map(Evaluator.Finding::kind)
                    .toList();
        }

        void replaceRecorded(UUID id, java.util.function.UnaryOperator<RecordedOperation> change) {
            recorded.replaceAll(operation -> operation.operationId().equals(id) ? change.apply(operation) : operation);
        }
    }

    @Test
    void ownersThatAgreeWithTransactionsYieldNothing() {
        assertThat(new World().kinds()).isEmpty();
    }

    @Test
    void anEffectNobodyRecordedIsUnknownAtEveryOwner() {
        World world = new World();
        UUID stray = UUID.randomUUID();
        world.effects.add(new WalletEvidence.Effects(stray, INTENT, Set.of("CREDIT")));
        world.journals.add(new JournalFact(UUID.randomUUID(), stray, INTENT, null, null));

        assertThat(world.kinds()).containsExactly(Evaluator.Kind.UNKNOWN_OPERATION, Evaluator.Kind.UNKNOWN_OPERATION);
    }

    @Test
    void anotherIntentThanTheRecordedOneIsAConflictAtTheWalletAndTheLedger() {
        World world = new World();
        world.replaceRecorded(
                WIN,
                operation -> new RecordedOperation(
                        operation.operationId(),
                        operation.type(),
                        operation.status(),
                        operation.blocked(),
                        operation.reservationId(),
                        "b".repeat(64),
                        operation.journalId(),
                        operation.identityVersion(),
                        operation.completedSteps()));

        assertThat(world.kinds()).containsExactly(Evaluator.Kind.INTENT_MISMATCH, Evaluator.Kind.INTENT_MISMATCH);
    }

    @Test
    void anEffectWithoutFingerprintCannotBeVerified() {
        World world = new World();
        world.effects.set(1, new WalletEvidence.Effects(WIN, null, Set.of("DECISION", "CAPTURE")));
        world.journals.set(0, new JournalFact(JOURNAL, WIN, null, STAKE, null));

        assertThat(world.kinds())
                .containsExactly(Evaluator.Kind.LEGACY_UNVERIFIABLE, Evaluator.Kind.LEGACY_UNVERIFIABLE);
    }

    @Test
    void anOperationOlderThanDerivedIdentitiesCannotBeVerifiedEvenWithAFingerprint() {
        World world = new World();
        world.replaceRecorded(
                WIN,
                operation -> new RecordedOperation(
                        operation.operationId(),
                        operation.type(),
                        operation.status(),
                        operation.blocked(),
                        operation.reservationId(),
                        operation.payloadHash(),
                        operation.journalId(),
                        null,
                        operation.completedSteps()));

        assertThat(world.kinds())
                .containsExactly(Evaluator.Kind.LEGACY_UNVERIFIABLE, Evaluator.Kind.LEGACY_UNVERIFIABLE);
    }

    @Test
    void anEffectOfARejectedOperationIsFound() {
        World world = new World();
        world.replaceRecorded(
                WIN,
                operation -> new RecordedOperation(
                        operation.operationId(),
                        operation.type(),
                        "REJECTED",
                        false,
                        operation.reservationId(),
                        operation.payloadHash(),
                        operation.journalId(),
                        operation.identityVersion(),
                        operation.completedSteps()));

        assertThat(world.kinds()).contains(Evaluator.Kind.EFFECT_OF_REJECTED);
    }

    @Test
    void aRecordedStepWhoseEffectIsGoneIsMissing() {
        World lostLedger = new World();
        lostLedger.journals.clear();
        assertThat(lostLedger.kinds()).contains(Evaluator.Kind.MISSING_EFFECT);

        World lostCapture = new World();
        lostCapture.effects.set(1, new WalletEvidence.Effects(WIN, INTENT, Set.of("DECISION")));
        assertThat(lostCapture.kinds()).containsExactly(Evaluator.Kind.MISSING_EFFECT);

        World lostHold = new World();
        lostHold.effects.remove(0);
        assertThat(lostHold.kinds()).containsExactly(Evaluator.Kind.MISSING_EFFECT);
    }

    @Test
    void aStepThatHasNoReceiptYetIsNotMissing() {
        World world = new World();
        world.replaceRecorded(
                WIN,
                operation -> new RecordedOperation(
                        operation.operationId(),
                        operation.type(),
                        "PENDING",
                        false,
                        operation.reservationId(),
                        operation.payloadHash(),
                        null,
                        operation.identityVersion(),
                        Set.of("WALLET_BIND")));
        world.journals.clear();
        world.effects.set(1, new WalletEvidence.Effects(WIN, INTENT, Set.of("DECISION")));
        world.reservationState = "FINALIZE_PENDING";
        world.holdState = "ACTIVE";

        assertThat(world.kinds()).isEmpty();
    }

    @Test
    void anotherJournalThanTheRecordedOneIsAnIdentityMismatch() {
        World world = new World();
        world.journals.set(0, new JournalFact(UUID.randomUUID(), WIN, INTENT, STAKE, null));

        assertThat(world.kinds()).containsExactly(Evaluator.Kind.JOURNAL_ID_MISMATCH);
    }

    @Test
    void twoSettlementsOfOneReservationAreDuplicates() {
        World world = new World();
        world.journals.add(new JournalFact(UUID.randomUUID(), WIN, INTENT, STAKE, null));

        assertThat(world.kinds()).contains(Evaluator.Kind.DUPLICATE_SETTLEMENT);
    }

    @Test
    void aSettledReservationNeedsItsSettlementAndAnUnsettledOneMustNotHaveOne() {
        World lacking = new World();
        lacking.journals.set(0, new JournalFact(JOURNAL, WIN, INTENT, null, null));
        assertThat(lacking.kinds()).containsExactly(Evaluator.Kind.SETTLEMENT_MISMATCH);

        World forgotten = new World();
        // Transactions forgot the win: the reservation is reserved again and a journal says otherwise.
        forgotten.reservationState = "RESERVED";
        assertThat(forgotten.kinds()).contains(Evaluator.Kind.SETTLEMENT_MISMATCH);

        World foreign = new World();
        foreign.journals.set(0, new JournalFact(JOURNAL, WIN, INTENT, UUID.randomUUID(), null));
        assertThat(foreign.kinds()).contains(Evaluator.Kind.SETTLEMENT_MISMATCH);
    }

    @Test
    void theDecisionOfAHoldMustBelongToTheOperationThatTransactionsRecorded() {
        World competing = new World();
        competing.decidedBy = UUID.randomUUID();
        assertThat(competing.kinds()).containsExactly(Evaluator.Kind.HOLD_DECISION_MISMATCH);

        World undecided = new World();
        undecided.decidedBy = null;
        assertThat(undecided.kinds()).containsExactly(Evaluator.Kind.HOLD_DECISION_MISMATCH);

        World pendingWithAnother = new World();
        pendingWithAnother.reservationState = "FINALIZE_PENDING";
        pendingWithAnother.holdState = "ACTIVE";
        pendingWithAnother.decidedBy = UUID.randomUUID();
        assertThat(pendingWithAnother.kinds()).contains(Evaluator.Kind.HOLD_DECISION_MISMATCH);
    }

    @Test
    void aFreezeThatTheWalletNoLongerHoldsIsFoundOnlyWhileTheWalletIsActive() {
        World lost = new World();
        lost.walletFreezeSequence = 1;
        lost.recordedFreezeSequence = 3;
        assertThat(lost.kinds()).containsExactly(Evaluator.Kind.FREEZE_REGRESSION);

        World released = new World();
        released.walletFreezeSequence = 3;
        released.recordedFreezeSequence = 3;
        assertThat(released.kinds()).isEmpty();

        World stillFrozen = new World();
        stillFrozen.walletStatus = "FROZEN";
        stillFrozen.walletFreezeSequence = 1;
        stillFrozen.recordedFreezeSequence = 3;
        assertThat(stillFrozen.kinds()).isEmpty();
    }
}
