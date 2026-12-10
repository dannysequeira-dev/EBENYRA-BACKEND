package com.ebenyra.reconciliation.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The checks that only a recovery needs, because a restore can make one database disagree with
 * another about what was done: who owns each effect, whether the intent behind an effect is the one
 * that Transactions recorded, whether every recorded step has its effect, whether a settlement is
 * unique and agrees with its reservation, who holds the decision of a hold, and whether a freeze was
 * lost. Pure and deterministic. It reads the findings of one wallet; money and holds are compared
 * by {@link Evaluator} and {@link HoldCheck}.
 */
public final class RecoveryEvaluator {

    private static final Set<String> SETTLED =
            Set.of("SETTLED_WIN", "SETTLED_LOSS", "SETTLED_PAYOUT", "REVERSAL_PENDING", "REVERSED");
    private static final Set<String> UNSETTLED =
            Set.of("RESERVE_PENDING", "RESERVED", "RESERVE_REJECTED", "RELEASE_PENDING", "VOIDED");
    private static final Map<String, String> WALLET_STEPS = Map.of(
            "WALLET_HOLD", "HOLD",
            "WALLET_BIND", "DECISION",
            "WALLET_CAPTURE", "CAPTURE",
            "WALLET_CREDIT", "CREDIT",
            "WALLET_RELEASE", "RELEASE");

    private RecoveryEvaluator() {}

    public static List<Evaluator.Finding> evaluate(RecoveryReading reading) {
        List<Evaluator.Finding> findings = new ArrayList<>();
        Map<UUID, RecordedOperation> recorded = byId(reading.recordedAfter());
        Map<UUID, WalletEvidence.Effects> effects = reading.wallet().operations().stream()
                .collect(Collectors.toMap(WalletEvidence.Effects::operationId, Function.identity()));
        Map<UUID, List<JournalFact>> journalsOfOperation =
                reading.journals().stream().collect(Collectors.groupingBy(JournalFact::operationId));

        for (WalletEvidence.Effects effect : reading.wallet().operations()) {
            identity(findings, "Wallet", null, effect.operationId(), effect.intentHash(), recorded);
        }
        for (JournalFact journal : reading.journals()) {
            identity(findings, "Ledger", journal.journalId(), journal.operationId(), journal.intentHash(), recorded);
            RecordedOperation operation = recorded.get(journal.operationId());
            if (operation != null
                    && operation.journalId() != null
                    && !operation.journalId().equals(journal.journalId())) {
                findings.add(new Evaluator.Finding(
                        Evaluator.Kind.JOURNAL_ID_MISMATCH,
                        journal.journalId(),
                        "Operation " + journal.operationId() + " recorded journal " + operation.journalId()
                                + " and the Ledger holds " + journal.journalId(),
                        QuarantineProposal.ofOrNull(
                                "OPERATION",
                                operation.operationId(),
                                operation.operationId(),
                                operation.payloadHash())));
            }
        }
        missingEffects(findings, reading, effects, journalsOfOperation);
        settlements(findings, reading);
        holdDecisions(findings, reading, recorded, effects);
        if (reading.wallet().status().equals("ACTIVE")
                && reading.wallet().freezeSequence() < reading.recordedFreezeSequence()) {
            findings.add(new Evaluator.Finding(
                    Evaluator.Kind.FREEZE_REGRESSION,
                    null,
                    "The wallet was frozen up to sequence " + reading.recordedFreezeSequence() + " and now reports "
                            + reading.wallet().freezeSequence() + " while active"));
        }
        return findings;
    }

    private static Map<UUID, RecordedOperation> byId(List<RecordedOperation> operations) {
        return operations.stream().collect(Collectors.toMap(RecordedOperation::operationId, Function.identity()));
    }

    /** An owner effect needs an operation of Transactions with the same intent, and that is not rejected. */
    private static void identity(
            List<Evaluator.Finding> findings,
            String owner,
            UUID journalId,
            UUID operationId,
            String intentHash,
            Map<UUID, RecordedOperation> recorded) {
        RecordedOperation operation = recorded.get(operationId);
        if (operation == null) {
            // The owner's own fingerprint is the only intent there is: nothing is recorded to compare it with.
            findings.add(new Evaluator.Finding(
                    Evaluator.Kind.UNKNOWN_OPERATION,
                    journalId,
                    owner + " holds an effect of operation " + operationId + " that Transactions does not know",
                    QuarantineProposal.ofOrNull("OPERATION", operationId, operationId, intentHash)));
            return;
        }
        // Whatever stands for the operation is the intent that Transactions recorded, never the owner's.
        if (operation.isLegacy() || intentHash == null) {
            findings.add(new Evaluator.Finding(
                    Evaluator.Kind.LEGACY_UNVERIFIABLE,
                    journalId,
                    owner + " holds an effect of operation " + operationId + " without an intent fingerprint",
                    QuarantineProposal.ofOrNull("LEGACY", operationId, operationId, operation.payloadHash())));
        } else if (!intentHash.equals(operation.payloadHash())) {
            findings.add(new Evaluator.Finding(
                    Evaluator.Kind.INTENT_MISMATCH,
                    journalId,
                    owner + " holds operation " + operationId + " under another intent than Transactions recorded",
                    QuarantineProposal.ofOrNull("OPERATION", operationId, operationId, operation.payloadHash())));
        }
        if (operation.isRejected()) {
            findings.add(new Evaluator.Finding(
                    Evaluator.Kind.EFFECT_OF_REJECTED,
                    journalId,
                    owner + " holds an effect of operation " + operationId + ", which Transactions rejected",
                    QuarantineProposal.ofOrNull("OPERATION", operationId, operationId, operation.payloadHash())));
        }
    }

    /** A receipt is written after its owner committed, so a step with a receipt must have its effect. */
    private static void missingEffects(
            List<Evaluator.Finding> findings,
            RecoveryReading reading,
            Map<UUID, WalletEvidence.Effects> effects,
            Map<UUID, List<JournalFact>> journalsOfOperation) {
        Map<UUID, RecordedOperation> later = byId(reading.recordedAfter());
        for (RecordedOperation operation : reading.recordedBefore()) {
            RecordedOperation current = later.getOrDefault(operation.operationId(), operation);
            // A lost effect of an operation that Transactions reports as done is not completed by anyone:
            // nothing sends it again outside reassertion, and nothing may adopt it without a governed
            // decision, which does not exist. Only an operation that is still going can be quarantined, and
            // then only its recorded intent can complete it.
            QuarantineProposal proposal = current.status().equals("SUCCEEDED")
                    ? null
                    : QuarantineProposal.ofOrNull(
                            "OPERATION", current.operationId(), current.operationId(), current.payloadHash());
            for (String step : operation.completedSteps().stream().sorted().toList()) {
                if (step.equals("LEDGER_POST") || step.equals("LEDGER_REVERSE")) {
                    boolean present = journalsOfOperation.containsKey(operation.operationId());
                    if (!present) {
                        findings.add(new Evaluator.Finding(
                                Evaluator.Kind.MISSING_EFFECT,
                                current.journalId(),
                                "Operation " + operation.operationId() + " recorded " + step
                                        + " and the Ledger has no journal for it",
                                proposal));
                    }
                } else if (WALLET_STEPS.containsKey(step)) {
                    WalletEvidence.Effects done = effects.get(operation.operationId());
                    if (done == null || !done.effects().contains(WALLET_STEPS.get(step))) {
                        findings.add(new Evaluator.Finding(
                                Evaluator.Kind.MISSING_EFFECT,
                                null,
                                "Operation " + operation.operationId() + " recorded " + step
                                        + " and the Wallet has no such effect",
                                proposal));
                    }
                }
            }
        }
    }

    /** One settlement journal per reservation, and exactly the reservations that are settled have one. */
    private static void settlements(List<Evaluator.Finding> findings, RecoveryReading reading) {
        Map<UUID, List<JournalFact>> settlements = reading.journals().stream()
                .filter(journal -> journal.reservationId() != null && journal.reversalOf() == null)
                .collect(Collectors.groupingBy(JournalFact::reservationId));
        settlements.forEach((reservation, journals) -> {
            if (journals.size() > 1) {
                findings.add(new Evaluator.Finding(
                        Evaluator.Kind.DUPLICATE_SETTLEMENT,
                        journals.getFirst().journalId(),
                        "Reservation " + reservation + " has " + journals.size() + " settlement journals"));
            }
        });
        Set<UUID> known = new HashSet<>();
        for (Obligations.Reserved reservation : reading.obligations().reservations()) {
            known.add(reservation.reservationId());
            int count = settlements
                    .getOrDefault(reservation.reservationId(), List.of())
                    .size();
            // More than one is reported once, as a duplicate.
            boolean consistent = SETTLED.contains(reservation.state())
                    ? count >= 1
                    : !UNSETTLED.contains(reservation.state()) || count == 0;
            if (!consistent) {
                // A reservation that Transactions still holds unsettled while the Ledger settled it once: only
                // the operation that the Ledger journaled, with its own intent, may complete it.
                List<JournalFact> journals = settlements.getOrDefault(reservation.reservationId(), List.of());
                QuarantineProposal proposal = UNSETTLED.contains(reservation.state()) && journals.size() == 1
                        ? QuarantineProposal.ofOrNull(
                                "RESERVATION",
                                reservation.reservationId(),
                                journals.getFirst().operationId(),
                                journals.getFirst().intentHash())
                        : null;
                findings.add(new Evaluator.Finding(
                        Evaluator.Kind.SETTLEMENT_MISMATCH,
                        null,
                        "Reservation " + reservation.reservationId() + " is " + reservation.state() + " and has "
                                + count + " settlement journals",
                        proposal));
            }
        }
        settlements.forEach((reservation, journals) -> {
            if (!known.contains(reservation)) {
                findings.add(new Evaluator.Finding(
                        Evaluator.Kind.SETTLEMENT_MISMATCH,
                        journals.getFirst().journalId(),
                        "A settlement journal belongs to reservation " + reservation
                                + ", which Transactions does not hold for this wallet"));
            }
        });
    }

    /** The operation that holds the decision of a hold must be the one that Transactions recorded. */
    private static void holdDecisions(
            List<Evaluator.Finding> findings,
            RecoveryReading reading,
            Map<UUID, RecordedOperation> recorded,
            Map<UUID, WalletEvidence.Effects> effects) {
        Map<UUID, WalletHolds.Held> holds = reading.holds().holds().stream()
                .collect(Collectors.toMap(WalletHolds.Held::holdId, Function.identity()));
        for (Obligations.Reserved reservation : reading.obligations().reservations()) {
            WalletHolds.Held hold = holds.get(reservation.reservationId());
            if (hold == null) {
                continue;
            }
            Set<UUID> decisions = recorded.values().stream()
                    .filter(operation -> reservation.reservationId().equals(operation.reservationId()))
                    .filter(RecordedOperation::isDecision)
                    .filter(operation -> !operation.isRejected())
                    .map(RecordedOperation::operationId)
                    .collect(Collectors.toSet());
            UUID decidedBy = hold.decidedBy();
            boolean agrees;
            if (SETTLED.contains(reservation.state()) || reservation.state().equals("VOIDED")) {
                agrees = decidedBy != null && decisions.contains(decidedBy);
            } else {
                agrees = decidedBy == null || decisions.isEmpty() || decisions.contains(decidedBy);
            }
            if (!agrees) {
                // Only the decision that the Wallet holds may complete the reservation, with the intent that the
                // Wallet stored for it. When nobody decided, there is nothing to hold the stake to.
                WalletEvidence.Effects decision = decidedBy == null ? null : effects.get(decidedBy);
                QuarantineProposal proposal = decision == null
                        ? null
                        : QuarantineProposal.ofOrNull(
                                "RESERVATION", reservation.reservationId(), decidedBy, decision.intentHash());
                findings.add(new Evaluator.Finding(
                        Evaluator.Kind.HOLD_DECISION_MISMATCH,
                        null,
                        "Hold " + hold.holdId() + " is decided by "
                                + (decidedBy == null ? "nobody" : "operation " + decidedBy)
                                + " and Transactions records " + decisions.size() + " decision"
                                + (decisions.size() == 1 ? "" : "s") + " for reservation "
                                + reservation.reservationId(),
                        proposal));
            }
        }
    }
}
