package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.DueAuthority;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Asks the event owner again before the authority of a board lapses, so that an event stays offered only while its
 * owner keeps stating it. It extends what still counts and revives nothing.
 */
public class AuthorityService {

    private static final String ACTOR = "authority-renewal";

    private final BoardStore store;
    private final BoardFacts facts;
    private final Fixtures fixtures;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;

    public AuthorityService(
            BoardStore store,
            BoardFacts facts,
            Fixtures fixtures,
            UnitOfWork transaction,
            Clock clock,
            Duration maxAuthorityAge) {
        this.store = store;
        this.facts = facts;
        this.fixtures = fixtures;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    /**
     * Renews at most {@code limit} boards. A board that cannot be renewed is left to lapse; the first failure is
     * thrown after the others were tried.
     */
    public void renew(int limit) {
        Instant now = clock.instant();
        RuntimeException failure = null;
        for (DueAuthority due : transaction.readOnly(
                () -> store.due(now.minus(maxAuthorityAge), now.minus(maxAuthorityAge.dividedBy(2)), limit))) {
            try {
                renew(due);
            } catch (RuntimeException failed) {
                if (failure == null) {
                    failure = failed;
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Asks the owner again for every event that is on a board, for facts that were lost. An event that cannot be read
     * loses its authority: nothing stays offered on a statement that a lost fact may have withdrawn.
     */
    public void reconcile() {
        for (DueAuthority on : onBoards()) {
            try {
                Instant asked = clock.instant().truncatedTo(ChronoUnit.MICROS);
                EventBoard.Sporting sporting = fixtures.find(
                                on.scope().tenantId(), on.scope().bookId(), on.eventId())
                        .orElseThrow(() -> new IllegalStateException("The event owner no longer knows the event"));
                transaction.run(() -> BoardObservation.record(
                        store, facts, on.scope(), on.eventId(), sporting, asked, ACTOR, maxAuthorityAge, false));
            } catch (RuntimeException unread) {
                transaction.run(() -> distrust(on, "OWNER_UNREAD_AFTER_GAP"));
            }
        }
    }

    /** A fact of this event could not be applied, so nothing of it stays offered in any book. */
    public void distrustEvent(UUID tenantId, UUID eventId) {
        List<UUID> books = transaction.call(() -> {
            store.ownerStated(tenantId, eventId, 0);
            return store.books(tenantId, eventId);
        });
        // One transaction for each book: lowering many at once would not fit the bound of a publishing transaction
        // and would then lower none.
        RuntimeException failure = null;
        for (UUID book : books) {
            try {
                transaction.run(
                        () -> distrust(new DueAuthority(new Scope(tenantId, book), eventId), "OWNER_FACT_QUARANTINED"));
            } catch (RuntimeException failed) {
                failure = failed;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** Facts can no longer be read at all, so no board stays on. */
    public void distrustAll() {
        for (DueAuthority on : onBoards()) {
            transaction.run(() -> distrust(on, "OWNER_FACTS_BLOCKED"));
        }
    }

    /** Every book with a board, on or not. */
    public List<Scope> boardScopes() {
        return transaction.readOnly(store::scopes);
    }

    private List<DueAuthority> onBoards() {
        return transaction.readOnly(() -> store.due(Instant.EPOCH, clock.instant(), Integer.MAX_VALUE));
    }

    private void distrust(DueAuthority on, String reason) {
        store.ownerStated(on.scope().tenantId(), on.eventId(), 0);
        EventBoard before = store.lock(on.scope(), on.eventId());
        EventBoard after = before.distrusted();
        if (after.revision() != before.revision()) {
            store.save(on.scope(), on.eventId(), after);
            store.record(on.scope(), on.eventId(), after, ACTOR, reason);
            facts.changed(on.scope(), on.eventId(), after);
        }
    }

    private void renew(DueAuthority due) {
        Instant asked = clock.instant().truncatedTo(ChronoUnit.MICROS);
        EventBoard.Sporting sporting = fixtures.find(
                        due.scope().tenantId(), due.scope().bookId(), due.eventId())
                .orElseThrow(() -> new IllegalStateException("The event owner no longer knows the event"));
        transaction.run(() -> {
            // The owner statement before the board, as every writer of both does.
            store.ownerStated(due.scope().tenantId(), due.eventId(), 0);
            EventBoard before = store.lock(due.scope(), due.eventId());
            // Judged again under the lock: it may have been taken off, lapsed or stated anew meanwhile.
            if (!before.renewable(clock.instant(), maxAuthorityAge)) {
                return;
            }
            BoardObservation.record(
                    store, facts, due.scope(), due.eventId(), sporting, asked, ACTOR, maxAuthorityAge, false);
        });
    }
}
