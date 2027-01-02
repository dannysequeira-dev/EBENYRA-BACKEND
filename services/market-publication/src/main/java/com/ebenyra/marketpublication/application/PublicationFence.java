package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.FenceSource;
import com.ebenyra.marketpublication.application.port.FenceStore;
import com.ebenyra.marketpublication.domain.Fence;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The publication fence of F012-02. A new publication or opening of an offer is admitted only if the fence of the book
 * is open and was confirmed at most {@link #MAX_AGE} ago. The time of a confirmation is when this process sent the
 * question, on its monotonic clock, and is never stored: after a start nothing is admitted until the first answer.
 * Taking off, suspending, closing and withdrawing are never asked here.
 */
public class PublicationFence {

    public static final Duration MAX_AGE = Duration.ofSeconds(10);

    private static final Logger LOG = LoggerFactory.getLogger(PublicationFence.class);

    /**
     * @param enabled false where no book is fenced yet, as for the books before their cutover
     * @param books what is asked for; a fenced book that is not named is never confirmed
     * @param exempt books that stay without a fence until their cutover
     * @param epochFloor an answer of an earlier security epoch is ignored
     */
    public record Settings(boolean enabled, List<Scope> books, Set<Scope> exempt, long epochFloor) {
        public Settings {
            books = List.copyOf(books);
            exempt = Set.copyOf(exempt);
            if (enabled && books.isEmpty()) {
                throw new IllegalStateException("An enabled fence names its books: otherwise no book ever publishes");
            }
            if (enabled && books.stream().anyMatch(exempt::contains)) {
                throw new IllegalStateException("A book is fenced or exempt, never both");
            }
        }
    }

    private final Settings settings;
    private final FenceStore store;
    private final FenceSource source;
    private final UnitOfWork transaction;
    private final LongSupplier nanos;
    private final Map<Scope, Long> confirmed = new ConcurrentHashMap<>();

    public PublicationFence(
            Settings settings, FenceStore store, FenceSource source, UnitOfWork transaction, LongSupplier nanos) {
        this.settings = settings;
        this.store = store;
        this.source = source;
        this.transaction = transaction;
        this.nanos = nanos;
    }

    public boolean enabled() {
        return settings.enabled();
    }

    /**
     * Asks inside the publishing transaction, before any other lock, and holds the fence row until it ends. Unconfirmed
     * is retryable and stored nowhere; blocked is a final refusal.
     */
    void requireOpen(Scope scope) {
        if (!settings.enabled() || settings.exempt().contains(scope)) {
            return;
        }
        var held = store.lock(scope);
        Long at = confirmed.get(scope);
        if (held.isEmpty() || at == null || nanos.getAsLong() - at > MAX_AGE.toNanos()) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "FENCE_UNCONFIRMED",
                    "Whether the book may publish cannot be confirmed; try again shortly",
                    true);
        }
        if (!held.get().open()) {
            throw Problem.conflict("BOOK_BLOCKED", "The book may not publish");
        }
    }

    /** One round over the named books, in pages. A page that fails confirms nothing; the others are still asked. */
    public void pull() {
        if (!settings.enabled()) {
            return;
        }
        List<Scope> books = settings.books();
        RuntimeException failed = null;
        for (int from = 0; from < books.size(); from += FenceSource.MAX_BOOKS) {
            List<Scope> page = books.subList(from, Math.min(from + FenceSource.MAX_BOOKS, books.size()));
            try {
                long sent = nanos.getAsLong();
                apply(page, source.pull(page), sent);
            } catch (RuntimeException unanswered) {
                failed = unanswered;
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    private void apply(List<Scope> asked, FenceSource.Answer answer, long sent) {
        if (answer.securityEpoch() < settings.epochFloor()) {
            LOG.error("A fence answer of epoch {} is below the floor and ignored", answer.securityEpoch());
            return;
        }
        for (FenceSource.Stated stated : answer.fences()) {
            if (!asked.contains(stated.scope())) {
                continue;
            }
            Fence next = new Fence(answer.securityEpoch(), stated.version(), stated.open());
            var held = transaction.readOnly(() -> store.find(stated.scope())).orElse(null);
            var judged = Fence.judge(held, next);
            if (!judged.confirms()) {
                continue;
            }
            if (!judged.fence().equals(held)) {
                // Nothing is admitted on an earlier confirmation while the change is being written.
                if (!judged.fence().open()) {
                    confirmed.remove(stated.scope());
                }
                transaction.run(() -> {
                    var locked = store.lock(stated.scope()).orElse(null);
                    var again = Fence.judge(locked, next);
                    if (!again.fence().equals(locked)) {
                        store.save(stated.scope(), again.fence());
                    }
                });
            }
            if (judged.contradiction()) {
                LOG.error(
                        "Book {} was stated twice with one number; it stays blocked",
                        stated.scope().bookId());
            }
            confirmed.merge(stated.scope(), sent, (earlier, later) -> later - earlier > 0 ? later : earlier);
        }
    }
}
