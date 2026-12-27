package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.CardStore;
import com.ebenyra.experiencequery.application.port.CatalogNames;
import com.ebenyra.experiencequery.application.port.EventCards;
import com.ebenyra.experiencequery.domain.EventCard;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fills the cards that the board needs from their owners, ahead of any player request. An event without a complete
 * card is not listed, so a failure here hides and never invents.
 */
public class CardService {

    private static final int BATCH = 20;

    private final CardStore store;
    private final EventCards events;
    private final CatalogNames catalog;
    private final UnitOfWork transaction;
    private final List<Scope> scopes;
    // Where the next pass of each book goes on; used by the one worker thread.
    private final Map<Scope, UUID> next = new LinkedHashMap<>();

    public CardService(
            CardStore store, EventCards events, CatalogNames catalog, UnitOfWork transaction, List<Scope> scopes) {
        this.store = store;
        this.events = events;
        this.catalog = catalog;
        this.transaction = transaction;
        this.scopes = List.copyOf(scopes);
    }

    /** @return how many of the events looked at are still without a card */
    public int fill() {
        int unresolved = 0;
        for (Scope scope : scopes) {
            UUID after = next.getOrDefault(scope, new UUID(0, 0));
            List<CardStore.Missing> missing = transaction.readOnly(() -> store.missing(scope, after, BATCH));
            for (CardStore.Missing one : missing) {
                if (!resolved(scope, one)) {
                    unresolved++;
                }
            }
            next.put(
                    scope,
                    missing.size() < BATCH ? new UUID(0, 0) : missing.getLast().eventId());
        }
        return unresolved;
    }

    private boolean resolved(Scope scope, CardStore.Missing missing) {
        try {
            var card = events.find(scope, missing.eventId(), missing.revision());
            if (card.isEmpty()) {
                return false;
            }
            Map<EventCard.Named, String> names = new LinkedHashMap<>();
            for (EventCard.Named named : card.get().names()) {
                if (transaction.readOnly(() -> store.named(scope, named))) {
                    continue;
                }
                var name = catalog.find(scope, named);
                if (name.isEmpty()) {
                    return false;
                }
                names.put(named, name.get());
            }
            transaction.run(() -> store.keep(scope, card.get(), names));
            return true;
        } catch (RuntimeException failed) {
            // The owner did not answer; this event is tried again and the others go on.
            return false;
        }
    }
}
