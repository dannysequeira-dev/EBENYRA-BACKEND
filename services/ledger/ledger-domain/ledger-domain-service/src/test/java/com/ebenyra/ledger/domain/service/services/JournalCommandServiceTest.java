package com.ebenyra.ledger.domain.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.ledger.domain.core.entities.Journal;
import com.ebenyra.ledger.domain.core.valueobjects.IntentClaim;
import com.ebenyra.ledger.domain.service.dto.command.IntentDeclaration;
import com.ebenyra.ledger.domain.service.dto.command.PostingAccount;
import com.ebenyra.ledger.domain.service.dto.command.PostingLine;
import com.ebenyra.ledger.domain.service.dto.command.PostingSide;
import com.ebenyra.ledger.domain.service.dto.message.JournalMessage;
import com.ebenyra.ledger.domain.service.dto.response.JournalView;
import com.ebenyra.ledger.domain.service.ports.dataaccess.JournalRepository;
import com.ebenyra.ledger.domain.service.ports.input.service.JournalCommandService;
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
    private static final List<PostingLine> LINES = List.of(
            new PostingLine(PostingAccount.SYNTHETIC_FUNDING_CLEARING, null, PostingSide.D, "100"),
            new PostingLine(PostingAccount.PLAYER_CASH_LIABILITY, "w", PostingSide.C, "100.00"));

    private final Map<UUID, Journal> stored = new HashMap<>();
    private final Map<String, JournalRepository.Posting> postings = new HashMap<>();
    private final Map<UUID, JournalRepository.RecordedIntent> intents = new HashMap<>();
    private final List<JournalMessage> published = new ArrayList<>();
    private boolean refuseEveryAdd;

    private final JournalRepository journals = new JournalRepository() {
        @Override
        public boolean add(Scope scope, Journal journal, String postingKey, String payloadHash, IntentClaim claim) {
            if (refuseEveryAdd || postings.containsKey(postingKey)) {
                return false;
            }
            stored.put(journal.id(), journal);
            postings.put(postingKey, new Posting(journal.id(), payloadHash));
            intents.put(journal.operationId(), new RecordedIntent(journal.id(), claim.intentHash()));
            return true;
        }

        @Override
        public Optional<Journal> find(Scope scope, UUID journalId) {
            return Optional.ofNullable(stored.get(journalId));
        }

        @Override
        public Optional<RecordedIntent> findIntent(Scope scope, UUID operationId) {
            return Optional.ofNullable(intents.get(operationId));
        }

        @Override
        public Optional<Posting> findPosting(Scope scope, String postingKey) {
            return Optional.ofNullable(postings.get(postingKey));
        }

        @Override
        public Optional<RecordedPosting> findRecordedPosting(Scope scope, String postingKey) {
            return Optional.empty();
        }
    };

    private final UnitOfWork inline = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            return work.apply(new AdmittedContext(0, "-", "OPEN"));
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
            new JournalCommandServiceImpl(journals, (scope, message) -> published.add(message), inline);

    private static final IntentDeclaration INTENT = new IntentDeclaration("a".repeat(64), null);

    private JournalView post(String key, UUID operation) {
        return service.post(SCOPE, key, operation, CurrencyUnit.XTS, LINES, INTENT, false);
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

        service.reverse(SCOPE, original, "reversal", operation, INTENT, false);

        assertThat(postings.get("reversal").payloadHash()).isEqualTo(RequestHash.of("reverse", operation, original));
    }

    @Test
    void aMalformedPostingKeyIsRefusedOnlyAfterTheJournalIsValid() {
        assertProblem(
                () -> service.post(SCOPE, "bad key", UUID.randomUUID(), CurrencyUnit.XTS, List.of(), INTENT, false),
                "INVALID_JOURNAL");
        assertProblem(() -> post("bad key", UUID.randomUUID()), "INVALID_COMMAND_KEY");
        assertProblem(() -> post(null, UUID.randomUUID()), "INVALID_COMMAND_KEY");
        assertThat(stored).isEmpty();
    }

    @Test
    void aReversalReportsAMissingOrIrreversibleOriginalBeforeTheKey() {
        assertProblem(
                () -> service.reverse(SCOPE, UUID.randomUUID(), "bad key", UUID.randomUUID(), INTENT, false),
                "NOT_FOUND");
        UUID original = post("key", UUID.randomUUID()).journalId();
        UUID reversal = service.reverse(SCOPE, original, "reversal", UUID.randomUUID(), INTENT, false)
                .journalId();

        assertProblem(
                () -> service.reverse(SCOPE, reversal, "bad key", UUID.randomUUID(), INTENT, false), "NOT_REVERSIBLE");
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
    void oneKeyAndPayloadCannotStandForTwoIntents() {
        UUID operation = UUID.randomUUID();
        post("key", operation);

        assertProblem(
                () -> service.post(
                        SCOPE,
                        "key",
                        operation,
                        CurrencyUnit.XTS,
                        LINES,
                        new IntentDeclaration("b".repeat(64), null),
                        false),
                "OPERATION_CONFLICT");
        assertThat(published).hasSize(1);
    }

    @Test
    void anIntentFingerprintIsRequired() {
        for (String fingerprint : new String[] {null, "", "A".repeat(64), "a".repeat(63)}) {
            assertProblem(
                    () -> service.post(
                            SCOPE,
                            "key",
                            UUID.randomUUID(),
                            CurrencyUnit.XTS,
                            LINES,
                            new IntentDeclaration(fingerprint, null),
                            false),
                    "INVALID_REQUEST");
        }
        assertThat(stored).isEmpty();
    }

    @Test
    void aRefusalByAnotherUniquenessGuaranteeIsADuplicateEffect() {
        refuseEveryAdd = true;

        assertProblem(() -> post("key", UUID.randomUUID()), "DUPLICATE_EFFECT");
        assertThat(published).isEmpty();
    }
}
