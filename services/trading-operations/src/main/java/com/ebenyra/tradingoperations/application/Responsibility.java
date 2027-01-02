package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.application.port.ResponsibilityStore;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

/**
 * Whether standing work may go on, by the authority of the person responsible for its version. The identity owner is
 * asked outside any transaction; inside one only an answer that was asked for at most ten seconds ago, by this
 * process's monotonic clock, is used. An answer belongs to the person and the entry that it was asked about, so a late
 * one about a former person changes nothing.
 */
public class Responsibility implements Standing {

    private static final Duration FRESH = Duration.ofSeconds(10);
    private static final Duration FORGOTTEN = Duration.ofMinutes(2);
    private static final int MOST_KEPT = 10_000;

    private record Asked(Scope scope, Work work, long sequence, List<Scope> in) {}

    private record Kept(PersonAuthority.Answer answer, long sentAt) {}

    private final ResponsibilityStore store;
    private final PersonAuthority authority;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final LongSupplier nanos;
    private final BiPredicate<String, List<Scope>> configured;
    private final boolean authorsWithoutPerson;
    private final Map<Asked, Kept> answers = new ConcurrentHashMap<>();
    private final Map<Asked, Long> unknownSince = new ConcurrentHashMap<>();

    /**
     * @param configured whether a configured caller may still publish in all the books; the check of work that no person
     *     is responsible for
     * @param authorsWithoutPerson whether that check still counts: true until the cutover window ends
     */
    public Responsibility(
            ResponsibilityStore store,
            PersonAuthority authority,
            UnitOfWork transaction,
            Clock clock,
            LongSupplier nanos,
            BiPredicate<String, List<Scope>> configured,
            boolean authorsWithoutPerson) {
        this.store = store;
        this.authority = authority;
        this.transaction = transaction;
        this.clock = clock;
        this.nanos = nanos;
        this.configured = configured;
        this.authorsWithoutPerson = authorsWithoutPerson;
    }

    @Override
    public void ask(Scope scope, Work work, List<Scope> in) {
        var entry = transaction.readOnly(() -> store.latest(scope, work)).orElse(null);
        if (entry == null) {
            if (!authorsWithoutPerson) {
                needsConfirmation(scope, work, 1, "NO_RESPONSIBLE_PERSON");
            }
            return;
        }
        if (entry.person() == null) {
            forget(scope, work);
            return;
        }
        long sent = nanos.getAsLong();
        PersonAuthority.Answer combined = PersonAuthority.Answer.AUTHORIZED;
        for (Scope book : in) {
            var answer = authority.ask(book, entry.person());
            if (answer == PersonAuthority.Answer.DENIED) {
                combined = answer;
                break;
            }
            if (answer == PersonAuthority.Answer.UNKNOWN) {
                combined = answer;
            }
        }
        var asked = new Asked(scope, work, entry.sequence(), List.copyOf(in));
        if (answers.size() > MOST_KEPT) {
            answers.clear();
        }
        answers.put(asked, new Kept(combined, sent));
        if (combined == PersonAuthority.Answer.UNKNOWN) {
            unknownSince.putIfAbsent(asked, sent);
        } else {
            unknownSince.remove(asked);
        }
        if (combined == PersonAuthority.Answer.DENIED) {
            needsConfirmation(scope, work, entry.sequence() + 1, "AUTHORITY_DENIED");
        }
    }

    private void forget(Scope scope, Work work) {
        unknownSince
                .keySet()
                .removeIf(asked -> asked.scope().equals(scope) && asked.work().equals(work));
    }

    private void needsConfirmation(Scope scope, Work work, long sequence, String cause) {
        transaction.call(() -> store.claim(
                scope,
                work,
                new ResponsibilityStore.Entry(
                        sequence,
                        null,
                        null,
                        cause,
                        null,
                        "authority for automatic work ended",
                        clock.instant().truncatedTo(ChronoUnit.MICROS))));
        forget(scope, work);
    }

    @Override
    public PersonAuthority.Answer verdict(Scope scope, Work work, String author, List<Scope> in) {
        var entry = store.latest(scope, work).orElse(null);
        if (entry == null) {
            return authorsWithoutPerson && configured.test(author, in)
                    ? PersonAuthority.Answer.AUTHORIZED
                    : PersonAuthority.Answer.DENIED;
        }
        if (entry.person() == null) {
            return PersonAuthority.Answer.DENIED;
        }
        Kept kept = answers.get(new Asked(scope, work, entry.sequence(), List.copyOf(in)));
        return kept != null && nanos.getAsLong() - kept.sentAt() <= FRESH.toNanos()
                ? kept.answer()
                : PersonAuthority.Answer.UNKNOWN;
    }

    @Override
    public Optional<Attribution> responsible(Scope scope, Work work) {
        return store.latest(scope, work)
                .filter(entry -> entry.person() != null)
                .map(entry -> new Attribution("STAFF", entry.person(), entry.decisionId(), 0));
    }

    /** How long the oldest work whose authority cannot be told has waited; zero when there is none. */
    public Duration unknownFor() {
        long now = nanos.getAsLong();
        // Work that nothing asks about any more is not paused.
        unknownSince.keySet().removeIf(asked -> {
            Kept kept = answers.get(asked);
            return kept == null || now - kept.sentAt() > FORGOTTEN.toNanos();
        });
        return unknownSince.values().stream()
                .map(since -> Duration.ofNanos(now - since))
                .max(Duration::compareTo)
                .orElse(Duration.ZERO);
    }
}
