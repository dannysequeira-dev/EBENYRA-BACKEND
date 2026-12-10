package com.ebenyra.reconciliation.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compares the holds of a wallet with the reservations that must own them. Pure. It is only meaningful
 * when the holds belong to the wallet version that was still current after the obligations were read:
 * a hold is written before Transactions records that it exists, and ended before Transactions records
 * the end.
 */
public final class HoldCheck {

    private HoldCheck() {}

    public static List<Evaluator.Finding> check(WalletHolds wallet, Obligations obligations) {
        List<Evaluator.Finding> findings = new ArrayList<>();
        Map<UUID, WalletHolds.Held> holds = new HashMap<>();
        wallet.holds().forEach(hold -> holds.put(hold.holdId(), hold));
        for (Obligations.Reserved reservation : obligations.reservations()) {
            WalletHolds.Held hold = holds.remove(reservation.reservationId());
            findings.addAll(check(reservation, hold));
        }
        holds.values().stream()
                // A reversal holds funds under its own identifier while it takes them back.
                .filter(hold -> !obligations.reversalOperations().contains(hold.holdId()))
                .map(WalletHolds.Held::holdId)
                .sorted()
                .forEach(id -> findings.add(new Evaluator.Finding(
                        Evaluator.Kind.ORPHAN_HOLD, null, "No reservation or reversal owns hold " + id)));
        return findings;
    }

    private static List<Evaluator.Finding> check(Obligations.Reserved reservation, WalletHolds.Held hold) {
        String subject = "Reservation " + reservation.reservationId() + " is " + reservation.state();
        if (hold == null) {
            // Only before the hold is confirmed, or after it was refused, may there be none.
            boolean mayBeAbsent = reservation.state().equals("RESERVE_PENDING")
                    || reservation.state().equals("RESERVE_REJECTED");
            return mayBeAbsent
                    ? List.of()
                    : List.of(new Evaluator.Finding(
                            Evaluator.Kind.RESERVATION_WITHOUT_HOLD, null, subject + " and the Wallet has no hold"));
        }
        boolean consistent = switch (reservation.state()) {
            // Transactions leaves these states before an operation asks for the decision, so a
            // decided hold here belongs to an operation that Transactions no longer knows.
            case "RESERVE_PENDING", "RESERVED" -> hold.state().equals("ACTIVE") && hold.decidedBy() == null;
            case "FINALIZE_PENDING", "RELEASE_PENDING" -> true;
            case "SETTLED_WIN", "SETTLED_LOSS", "SETTLED_PAYOUT", "REVERSAL_PENDING", "REVERSED" ->
                hold.state().equals("CAPTURED");
            case "VOIDED" -> hold.state().equals("RELEASED");
            // A refused reservation has no hold, and an unknown state is never agreement.
            default -> false;
        };
        if (!consistent || !hold.amount().equals(reservation.amount())) {
            return List.of(new Evaluator.Finding(
                    Evaluator.Kind.RESERVATION_STATE_MISMATCH,
                    null,
                    subject + " for " + reservation.amount() + " and its hold is " + hold.state() + " for "
                            + hold.amount()));
        }
        return List.of();
    }
}
