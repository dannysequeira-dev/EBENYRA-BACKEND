package com.ebenyra.ledger.domain.core.entities;

import static com.ebenyra.ledger.domain.core.valueobjects.Account.GAMING_STAKES;
import static com.ebenyra.ledger.domain.core.valueobjects.Account.PLAYER_CASH_LIABILITY;
import static com.ebenyra.ledger.domain.core.valueobjects.Account.SYNTHETIC_FUNDING_CLEARING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.money.MoneyException;
import com.ebenyra.ledger.domain.core.events.JournalEvent;
import com.ebenyra.ledger.domain.core.valueobjects.PostingInstruction;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** The invariants of the journal aggregate, without a framework or a database. */
class JournalTest {

    private static PostingInstruction debit(String amount) {
        return new PostingInstruction(SYNTHETIC_FUNDING_CLEARING, "", Side.D, amount);
    }

    private static PostingInstruction credit(String ref, String amount) {
        return new PostingInstruction(PLAYER_CASH_LIABILITY, ref, Side.C, amount);
    }

    private static Journal post(PostingInstruction... lines) {
        return post(Arrays.asList(lines));
    }

    private static Journal post(List<PostingInstruction> lines) {
        return Journal.post(UUID.randomUUID(), UUID.randomUUID(), CurrencyUnit.XTS, lines);
    }

    private static void assertProblem(ThrowingCallable call, String code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    private static void assertMoneyError(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(MoneyException.class);
    }

    /** One debit of the given number of cents, matched by single-cent credits. */
    private static List<PostingInstruction> lines(int credits) {
        List<PostingInstruction> lines = new ArrayList<>();
        lines.add(debit(Money.ofMinor(CurrencyUnit.XTS, credits).toAmountString()));
        lines.addAll(Collections.nCopies(credits, credit("wallet", "0.01")));
        return lines;
    }

    @Test
    void aJournalNeedsBetweenTwoAndSixteenLines() {
        assertProblem(() -> post((List<PostingInstruction>) null), "INVALID_JOURNAL");
        assertProblem(() -> post(List.of()), "INVALID_JOURNAL");
        assertProblem(() -> post(debit("1.00")), "INVALID_JOURNAL");
        assertProblem(() -> post(lines(16)), "INVALID_JOURNAL");
        assertThat(post(lines(15)).entries()).hasSize(16);
    }

    @Test
    void everyLineNeedsAnAccountAndASide() {
        assertProblem(() -> post(debit("1.00"), null), "INVALID_JOURNAL");
        assertProblem(() -> post(debit("1.00"), new PostingInstruction(null, "w", Side.C, "1.00")), "INVALID_JOURNAL");
        assertProblem(
                () -> post(debit("1.00"), new PostingInstruction(PLAYER_CASH_LIABILITY, "w", null, "1.00")),
                "INVALID_JOURNAL");
    }

    @Test
    void lineAmountsMustBePositive() {
        assertProblem(() -> post(debit("0.00"), credit("w", "0.00")), "INVALID_AMOUNT");
        assertProblem(() -> post(debit("-1.00"), credit("w", "-1.00")), "INVALID_AMOUNT");
        assertMoneyError(() -> post(debit("x"), credit("w", "1.00")));
        assertMoneyError(() -> post(debit("1.001"), credit("w", "1.00")));
    }

    @Test
    void onlyTheClearingAccountIsUnqualified() {
        Journal journal = post(
                new PostingInstruction(SYNTHETIC_FUNDING_CLEARING, null, Side.D, "1"), credit("a".repeat(64), "1.00"));
        assertThat(journal.entries().getFirst().accountRef()).isEmpty();

        for (String ref : new String[] {"", null, "a".repeat(65), "no space"}) {
            assertProblem(() -> post(debit("1.00"), credit(ref, "1.00")), "INVALID_JOURNAL");
        }
        assertProblem(
                () -> post(
                        new PostingInstruction(SYNTHETIC_FUNDING_CLEARING, "w", Side.D, "1.00"), credit("w", "1.00")),
                "INVALID_JOURNAL");
    }

    @Test
    void debitsMustEqualCredits() {
        assertProblem(() -> post(debit("1.00"), credit("w", "0.99")), "UNBALANCED_JOURNAL");
    }

    @Test
    void checksRunInTheContractOrder() {
        assertProblem(() -> post(debit("x")), "INVALID_JOURNAL");
        assertProblem(() -> post(credit("no space", "1.00"), debit("x")), "INVALID_JOURNAL");
        assertMoneyError(() -> post(debit("x"), credit("no space", "1.00")));
        assertProblem(() -> post(debit("2.00"), credit("no space", "1.00")), "INVALID_JOURNAL");
        String huge = Money.ofMinor(CurrencyUnit.XTS, Long.MAX_VALUE).toAmountString();
        // The running balance overflows before the next line is checked.
        assertMoneyError(() -> post(debit(huge), debit(huge), credit("no space", "1.00")));
    }

    @Test
    void aReversalMirrorsEveryLineInOrderWithSidesSwapped() {
        Journal original = post(debit("3.00"), credit("w", "1.00"), credit("v", "2.00"));
        UUID id = UUID.randomUUID();

        Journal reversal = original.reversal(id, UUID.randomUUID());

        assertThat(reversal.id()).isEqualTo(id);
        assertThat(reversal.reversalOf()).isEqualTo(original.id());
        assertThat(reversal.currency()).isEqualTo(original.currency());
        assertThat(reversal.entries()).extracting(JournalEntry::side).containsExactly(Side.C, Side.D, Side.D);
        assertThat(reversal.entries())
                .containsExactlyElementsOf(original.entries().stream()
                        .map(entry -> new JournalEntry(
                                entry.account(),
                                entry.accountRef(),
                                entry.side().opposite(),
                                entry.amount()))
                        .toList());
    }

    @Test
    void aReversalCannotBeReversed() {
        Journal reversal = post(debit("1.00"), credit("w", "1.00")).reversal(UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> reversal.reversal(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.kind()).isEqualTo(ErrorKind.CONFLICT);
                    assertThat(problem.code()).isEqualTo("NOT_REVERSIBLE");
                });
    }

    @Test
    void aStoredJournalStaysReversibleEvenOutsideThePostingRules() {
        JournalEntry entry = new JournalEntry(GAMING_STAKES, "legacy ref", Side.D, Money.ofMinor(CurrencyUnit.XTS, 1));
        Journal stored = Journal.stored(
                UUID.randomUUID(), UUID.randomUUID(), CurrencyUnit.XTS, null, Collections.nCopies(17, entry));

        assertThat(stored.reversal(UUID.randomUUID(), UUID.randomUUID()).entries())
                .hasSize(17);
    }

    @Test
    void aPostingReportsPostedAndAReversalReportsReversed() {
        Journal journal = post(debit("1.00"), credit("w", "1.00"));
        UUID operation = UUID.randomUUID();

        assertThat(journal.event()).isEqualTo(new JournalEvent.Posted(journal.operationId()));
        assertThat(journal.reversal(UUID.randomUUID(), operation).event())
                .isEqualTo(new JournalEvent.Reversed(operation));
    }
}
