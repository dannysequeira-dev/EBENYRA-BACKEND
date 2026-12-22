package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.money.Money;
import com.ebenyra.transactions.domain.core.valueobjects.PostingLine;
import java.util.List;

/** The synthetic journal lines of ADR-017. */
public final class Postings {

    private static final String CLEARING = "SYNTHETIC_FUNDING_CLEARING";
    private static final String PLAYER_CASH = "PLAYER_CASH_LIABILITY";

    private Postings() {}

    public static List<PostingLine> of(MoneyOperation operation) {
        String wallet = operation.walletId().toString();
        return switch (operation.type()) {
            case DEPOSIT ->
                List.of(
                        line(CLEARING, "", "D", operation.amount()),
                        line(PLAYER_CASH, wallet, "C", operation.amount()));
            case FINALIZE_LOSS ->
                List.of(
                        line(PLAYER_CASH, wallet, "D", operation.capture()),
                        line("GAMING_STAKES", operation.product().name(), "C", operation.capture()));
            case FINALIZE_WIN ->
                List.of(
                        line(PLAYER_CASH, wallet, "D", operation.capture()),
                        line("GAMING_STAKES", operation.product().name(), "C", operation.capture()),
                        line("GAMING_PAYOUTS", operation.product().name(), "D", operation.credit()),
                        line(PLAYER_CASH, wallet, "C", operation.credit()));
            case FINALIZE_PAYOUT ->
                List.of(
                        line(PLAYER_CASH, wallet, "D", operation.capture()),
                        line(CLEARING, "", "C", operation.capture()));
            case RESERVE, CANCEL, REVERSE ->
                throw new IllegalStateException(operation.type() + " does not post new journal lines");
        };
    }

    private static PostingLine line(String account, String ref, String side, Money amount) {
        return new PostingLine(account, ref, side, amount);
    }
}
