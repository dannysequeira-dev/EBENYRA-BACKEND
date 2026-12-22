package com.ebenyra.ledger.domain.service.mappers;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.ledger.domain.core.valueobjects.Account;
import com.ebenyra.ledger.domain.core.valueobjects.PostingInstruction;
import com.ebenyra.ledger.domain.core.valueobjects.Side;
import com.ebenyra.ledger.domain.service.dto.command.PostingAccount;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.command.PostingSide;
import com.ebenyra.ledger.domain.service.dto.response.JournalAccount;
import com.ebenyra.ledger.domain.service.dto.response.JournalSide;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The contracts name the accounts and the sides as the core does, and the JSON of a request and of a journal is made of
 * those names.
 */
class JournalViewsTest {

    private static List<String> names(Enum<?>[] constants) {
        return Arrays.stream(constants).map(Enum::name).toList();
    }

    @Test
    void theContractsNameTheAccountsAndSidesAsTheCoreDoes() {
        assertThat(names(PostingAccount.values())).isEqualTo(names(Account.values()));
        assertThat(names(JournalAccount.values())).isEqualTo(names(Account.values()));
        assertThat(names(PostingSide.values())).isEqualTo(names(Side.values()));
        assertThat(names(JournalSide.values())).isEqualTo(names(Side.values()));
    }

    @Test
    void everyRequestedLineBecomesTheInstructionOfTheSameAccountAndSide() {
        for (PostingAccount account : PostingAccount.values()) {
            for (PostingSide side : PostingSide.values()) {
                List<PostingInstruction> instructions =
                        JournalViews.instructions(List.of(new PostingLine(account, "ref", side, "1.00")));

                assertThat(instructions)
                        .containsExactly(new PostingInstruction(
                                Account.valueOf(account.name()), "ref", Side.valueOf(side.name()), "1.00"));
            }
        }
    }

    @Test
    void anAbsentListLineAccountOrSideStaysAbsentSoThatTheJournalRefusesIt() {
        assertThat(JournalViews.instructions(null)).isNull();
        assertThat(JournalViews.instructions(java.util.Collections.singletonList(null)))
                .containsExactly((PostingInstruction) null);
        assertThat(JournalViews.instructions(List.of(new PostingLine(null, null, null, null))))
                .containsExactly(new PostingInstruction(null, null, null, null));
    }
}
