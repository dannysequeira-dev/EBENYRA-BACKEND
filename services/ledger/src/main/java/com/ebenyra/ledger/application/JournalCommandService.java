package com.ebenyra.ledger.application;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.application.port.JournalEventPublisher;
import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.domain.IntentClaim;
import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.ledger.domain.JournalEntry;
import com.ebenyra.ledger.domain.JournalIdentity;
import com.ebenyra.ledger.domain.PostingInstruction;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Posts and reverses journals, once per posting key. There is no update or delete use case. */
public class JournalCommandService {

    private static final Pattern POSTING_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,160}");

    private final JournalRepository journals;
    private final JournalEventPublisher events;
    private final UnitOfWork transaction;

    public JournalCommandService(JournalRepository journals, JournalEventPublisher events, UnitOfWork transaction) {
        this.journals = journals;
        this.events = events;
        this.transaction = transaction;
    }

    public JournalView post(
            Scope scope,
            String postingKey,
            UUID operationId,
            CurrencyUnit currency,
            List<PostingInstruction> lines,
            IntentClaim claim,
            boolean reassertion) {
        return transaction.admittedCall(mode(reassertion), () -> {
            Journal journal = Journal.post(JournalIdentity.of(scope, operationId), operationId, currency, lines);
            List<Object> fields = new ArrayList<>(List.of(
                    "post", operationId, currency.code(), journal.entries().size()));
            for (JournalEntry entry : journal.entries()) {
                fields.add(entry.account().name());
                fields.add(entry.accountRef());
                fields.add(entry.side().name());
                fields.add(entry.amount().minorUnits());
            }
            return record(scope, journal, postingKey, RequestHash.of(fields.toArray()), claim);
        });
    }

    /** The original is read and its mirror written in one transaction. */
    public JournalView reverse(
            Scope scope, UUID originalId, String postingKey, UUID operationId, IntentClaim claim, boolean reassertion) {
        return transaction.admittedCall(mode(reassertion), () -> {
            Journal original = journals.find(scope, originalId).orElseThrow(Problem::notFound);
            Journal reversal = original.reversal(JournalIdentity.of(scope, operationId), operationId);
            return record(scope, reversal, postingKey, RequestHash.of("reverse", operationId, originalId), claim);
        });
    }

    private static AdmissionMode mode(boolean reassertion) {
        return reassertion ? AdmissionMode.REASSERT : AdmissionMode.REGULAR;
    }

    private JournalView record(Scope scope, Journal journal, String postingKey, String hash, IntentClaim claim) {
        if (postingKey == null || !POSTING_KEY.matcher(postingKey).matches()) {
            throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed posting key is required");
        }
        claim.requireWellFormed();
        if (journals.add(scope, journal, postingKey, hash, claim)) {
            events.publish(scope, journal, journal.event());
            return stored(scope, journal.id());
        }
        // Checked after the insert lost: a journal that won a race is seen here too. It comes before the
        // posting key, because one key with one payload can still stand for two intents.
        journals.findIntent(scope, journal.operationId())
                .ifPresent(recorded -> claim.requireSameIntent(recorded.intentHash()));
        JournalRepository.Posting existing = journals.findPosting(scope, postingKey)
                // Another uniqueness guarantee refused it: one reversal per journal, one journal
                // per money operation, and one settlement per reservation.
                .orElseThrow(() -> Problem.conflict(
                        "DUPLICATE_EFFECT", "The operation or the reversed journal was already posted"));
        if (!existing.payloadHash().equals(hash)) {
            throw Problem.conflict("IDEMPOTENCY_CONFLICT", "The posting key was used with another payload");
        }
        return stored(scope, existing.journalId());
    }

    /** The answer describes what is persisted, for a new journal and for a replay alike. */
    private JournalView stored(Scope scope, UUID journalId) {
        return JournalView.of(journals.find(scope, journalId).orElseThrow(Problem::notFound));
    }
}
