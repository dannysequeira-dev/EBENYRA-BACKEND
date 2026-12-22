package com.ebenyra.transactions.domain.core.valueobjects;

import com.ebenyra.common.domain.money.Money;
import java.util.List;
import java.util.UUID;

/** What one saga step asks its owning service to do. */
public sealed interface StepCommand {

    record VerifyWallet(UUID walletId) implements StepCommand {}

    record PlaceHold(UUID holdId, Money amount) implements StepCommand {}

    record BindHold(UUID holdId) implements StepCommand {}

    record PostJournal(List<PostingLine> lines) implements StepCommand {
        public PostJournal {
            lines = List.copyOf(lines);
        }
    }

    record ReverseJournal(UUID originalJournalId) implements StepCommand {}

    record Capture(UUID holdId, UUID journalId, Money capture, Money release, Money credit) implements StepCommand {}

    record Credit(UUID journalId, Money amount) implements StepCommand {}

    record Release(UUID holdId) implements StepCommand {}
}
