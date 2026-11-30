package com.ebenyra.ledger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.ledger.application.port.JournalRepository;
import com.ebenyra.ledger.domain.Account;
import com.ebenyra.ledger.domain.Journal;
import com.ebenyra.ledger.domain.JournalEvent;
import com.ebenyra.ledger.domain.PostingInstruction;
import com.ebenyra.ledger.domain.Side;
import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.RequestHash;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.platform.core.UnitOfWork;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** The idempotency decisions of the posting use cases, over in-memory ports. */
class JournalCommandServiceTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final List<PostingInstruction> LINES = List.of(
            new PostingInstruction(Account.SYNTHETIC_FUNDING_CLEARING, null, Side.D, "100"),
            new PostingInstruction(Account.PLAYER_CASH_LIABILITY, "w", Side.C, "100.00"));

    private final Map<UUID, Journal> stored = new HashMap<>();
    private final Map<String, JournalRepository.Posting> postings = new HashMap<>();
    private final List<JournalEvent> published = new ArrayList<>();
    private boolean refuseEveryAdd;

    private final JournalRepository journals = new JournalRepository() {
        @Override
        public boolean add(Scope scope, Journal journal, String postingKey, String payloadHash) {
            if (refuseEveryAdd || postings.containsKey(postingKey)) {
                return false;
            }
            stored.put(journal.id(), journal);
            postings.put(postingKey, new Posting(journal.id(), payloadHash));
            return true;
        }

        @Override
        public Optional<Journal> find(Scope scope, UUID journalId) {
            return Optional.ofNullable(stored.get(journalId));
        }

        @Override
        public Optional<Posting> findPosting(Scope scope, String postingKey) {
            return Optional.ofNullable(postings.get(postingKey));
        }
    };

    private final UnitOfWork inline = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    };

    private final JournalCommandService service =
            new JournalCommandService(journals, (scope, journal, event) -> published.add(event), inline);

    private JournalView post(String key, UUID operation) {
        return service.post(SCOPE, key, operation, CurrencyUnit.XTS, LINES);
    }

    private static void assertProblem(ThrowingCallable call, String code) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void aPostingIsHashedFromItsNormalizedFields() {
        UUID operation = UUID.randomUUID();
        post("key", operation);

        assertThat(postings.get("key").payloadHash())
                .isEqualTo(RequestHash.of(
                        "post",
                        operation,
                        "XTS",
                        2,
                        "SYNTHETIC_FUNDING_CLEARING",
                        "",
                        "D",
                        10_000L,
                        "PLAYER_CASH_LIABILITY",
                        "w",
                        "C",
                        10_000L));
    }

    @Test
    void aReversalIsHashedFromTheOperationAndTheOriginal() {
        UUID original = post("key", UUID.randomUUID()).journalId();
        UUID operation = UUID.randomUUID();

        service.reverse(SCOPE, original, "reversal", operation);

        assertThat(postings.get("reversal").payloadHash()).isEqualTo(RequestHash.of("reverse", operation, original));
    }

    @Test
    void aMalformedPostingKeyIsRefusedOnlyAfterTheJournalIsValid() {
        assertProblem(
                () -> service.post(SCOPE, "bad key", UUID.randomUUID(), CurrencyUnit.XTS, List.of()),
                "INVALID_JOURNAL");
        assertProblem(() -> post("bad key", UUID.randomUUID()), "INVALID_COMMAND_KEY");
        assertProblem(() -> post(null, UUID.randomUUID()), "INVALID_COMMAND_KEY");
        assertThat(stored).isEmpty();
    }

    @Test
    void aReversalReportsAMissingOrIrreversibleOriginalBeforeTheKey() {
        assertProblem(() -> service.reverse(SCOPE, UUID.randomUUID(), "bad key", UUID.randomUUID()), "NOT_FOUND");
        UUID original = post("key", UUID.randomUUID()).journalId();
        UUID reversal =
                service.reverse(SCOPE, original, "reversal", UUID.randomUUID()).journalId();

        assertProblem(() -> service.reverse(SCOPE, reversal, "bad key", UUID.randomUUID()), "NOT_REVERSIBLE");
    }

    @Test
    void aReplayReturnsTheStoredJournalAndPublishesNothing() {
        UUID operation = UUID.randomUUID();
        JournalView first = post("key", operation);

        assertThat(post("key", operation)).isEqualTo(first);
        assertThat(published).hasSize(1);
    }

    @Test
    void aReplayWithAnotherPayloadIsAConflict() {
        post("key", UUID.randomUUID());

        assertProblem(() -> post("key", UUID.randomUUID()), "IDEMPOTENCY_CONFLICT");
        assertThat(published).hasSize(1);
    }

    @Test
    void aRefusalByAnotherUniquenessGuaranteeIsADuplicateEffect() {
        refuseEveryAdd = true;

        assertProblem(() -> post("key", UUID.randomUUID()), "DUPLICATE_EFFECT");
        assertThat(published).isEmpty();
    }
}
