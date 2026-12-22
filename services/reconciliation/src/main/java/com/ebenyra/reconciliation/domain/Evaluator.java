package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compares one wallet with the Ledger. Pure and deterministic.
 *
 * <p>Comparison is on the net effect per journal (credit minus debit of the player cash liability,
 * against credited minus captured in the Wallet), because a net-credit or net-debit reversal moves
 * only the net in the Wallet. The inputs are only meaningful if they were read in this order: wallet
 * snapshot, journals, pending operations, and the wallet version did not change meanwhile.
 */
public final class Evaluator {

    private Evaluator() {}

    public enum Kind {
        MOVEMENT_WITHOUT_JOURNAL,
        JOURNAL_WITHOUT_MOVEMENT,
        AMOUNT_MISMATCH,
        OPERATION_MISMATCH,
        BALANCE_MISMATCH,
        /** A journal that a blocked operation never applied to the Wallet. It will not apply itself. */
        BLOCKED_UNAPPLIED_JOURNAL,
        /** Transactions owns a stake that the Wallet does not hold. */
        RESERVATION_WITHOUT_HOLD,
        RESERVATION_STATE_MISMATCH,
        /** The Wallet holds funds that nothing in Transactions owns. */
        ORPHAN_HOLD,
        /** Player cash lines that no wallet explains; found outside the per-wallet comparison. */
        ORPHAN_LEDGER_ACCOUNT,
        /** An owner holds an effect of an operation that Transactions does not know. */
        UNKNOWN_OPERATION,
        /** An owner holds an operation under another intent than the one Transactions recorded. */
        INTENT_MISMATCH,
        /** An owner effect that has no fingerprint, so its intent cannot be verified. */
        LEGACY_UNVERIFIABLE,
        /** Transactions recorded a step whose effect the owner does not hold. */
        MISSING_EFFECT,
        /** The Ledger holds another journal for an operation than the one Transactions recorded. */
        JOURNAL_ID_MISMATCH,
        /** An owner holds an effect of an operation that Transactions rejected. */
        EFFECT_OF_REJECTED,
        DUPLICATE_SETTLEMENT,
        /** A reservation and the settlement journals of the Ledger disagree. */
        SETTLEMENT_MISMATCH,
        /** The operation that holds the decision of a hold is not the one Transactions recorded. */
        HOLD_DECISION_MISMATCH,
        /** A freeze that Reconciliation saw confirmed is gone from the Wallet. */
        FREEZE_REGRESSION
    }

    public record Movement(String kind, Money amount, UUID operationId, UUID journalId) {}

    public record Journal(UUID journalId, UUID operationId, Money debit, Money credit) {}

    /**
     * @param proposal the one quarantine that may stand for this finding, or null when no quarantine can
     */
    public record Finding(Kind kind, UUID journalId, String detail, QuarantineProposal proposal) {

        public Finding(Kind kind, UUID journalId, String detail) {
            this(kind, journalId, detail, null);
        }
    }

    /** {@code inFlight} marks journals whose Wallet step is still pending. */
    public record Result(List<Finding> findings, boolean inFlight) {

        public Result {
            findings = List.copyOf(findings);
        }
    }

    public static Result evaluate(
            CurrencyUnit currency,
            Money available,
            Money held,
            List<Movement> movements,
            List<Journal> journals,
            OpenOperations open) {
        List<Finding> findings = new ArrayList<>();
        Map<UUID, List<Movement>> byJournal = new LinkedHashMap<>();
        for (Movement movement : movements) {
            byJournal
                    .computeIfAbsent(movement.journalId(), id -> new ArrayList<>())
                    .add(movement);
        }
        Map<UUID, Journal> known = new HashMap<>();
        journals.forEach(journal -> known.put(journal.journalId(), journal));

        byJournal.forEach((journalId, applied) -> {
            if (!known.containsKey(journalId)) {
                findings.add(new Finding(
                        Kind.MOVEMENT_WITHOUT_JOURNAL, journalId, "The Ledger has no journal for the movement"));
            }
        });

        Money position = Money.zero(currency);
        Money awaited = Money.zero(currency);
        boolean inFlight = false;
        for (Journal journal : journals) {
            Money journalNet = journal.credit().minus(journal.debit());
            position = position.plus(journalNet);
            List<Movement> applied = byJournal.get(journal.journalId());
            if (applied == null) {
                if (open.blocked().contains(journal.operationId())) {
                    findings.add(new Finding(
                            Kind.BLOCKED_UNAPPLIED_JOURNAL,
                            journal.journalId(),
                            "A blocked operation has not applied a net effect of " + journalNet));
                } else if (open.advancing().contains(journal.operationId())) {
                    inFlight = true;
                    awaited = awaited.plus(journalNet);
                } else if (!journalNet.isZero()) {
                    findings.add(new Finding(
                            Kind.JOURNAL_WITHOUT_MOVEMENT,
                            journal.journalId(),
                            "No Wallet movement for a net effect of " + journalNet));
                }
                continue;
            }
            Money walletNet = Money.zero(currency);
            for (Movement movement : applied) {
                walletNet = "CREDIT".equals(movement.kind())
                        ? walletNet.plus(movement.amount())
                        : walletNet.minus(movement.amount());
                if (!movement.operationId().equals(journal.operationId())) {
                    findings.add(new Finding(
                            Kind.OPERATION_MISMATCH,
                            journal.journalId(),
                            "The movement and the journal belong to different operations"));
                }
            }
            if (!walletNet.equals(journalNet)) {
                findings.add(new Finding(
                        Kind.AMOUNT_MISMATCH,
                        journal.journalId(),
                        "Wallet " + walletNet + " against Ledger " + journalNet));
            }
        }
        Money expected = position.minus(awaited);
        Money actual = available.plus(held);
        if (!expected.equals(actual)) {
            findings.add(
                    new Finding(Kind.BALANCE_MISMATCH, null, "Wallet holds " + actual + " against Ledger " + expected));
        }
        return new Result(findings, inFlight);
    }
}
