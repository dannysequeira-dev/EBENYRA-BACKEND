package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.DueAuthority;
import com.ebenyra.marketpublication.application.port.Fixtures;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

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
