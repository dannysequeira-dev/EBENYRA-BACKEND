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

    /**
     * One pass over some of the events without a card.
     *
     * @param missing how many events of the boards are without a card afterwards
     * @param failure the first owner failure of the pass, null when there was none
     */
    public record Pass(int missing, String failure) {}

    public Pass fill() {
        String failure = null;
        int missing = 0;
        for (Scope scope : scopes) {
            UUID after = next.getOrDefault(scope, new UUID(0, 0));
            List<CardStore.Missing> batch = transaction.readOnly(() -> store.missing(scope, after, BATCH));
            for (CardStore.Missing one : batch) {
                try {
                    resolve(scope, one);
                } catch (RuntimeException failed) {
                    // This event is tried again and the others go on.
                    failure = failure == null ? failed.toString() : failure;
                }
            }
            next.put(
                    scope,
                    batch.size() < BATCH ? new UUID(0, 0) : batch.getLast().eventId());
            missing += transaction.readOnly(() -> store.countMissing(scope));
        }
        return new Pass(missing, failure);
    }

    private void resolve(Scope scope, CardStore.Missing missing) {
        var card = events.find(scope, missing.eventId(), missing.revision());
        if (card.isEmpty()) {
            return;
        }
        Map<EventCard.Named, String> names = new LinkedHashMap<>();
        for (EventCard.Named named : card.get().names()) {
            if (transaction.readOnly(() -> store.named(scope, named))) {
                continue;
            }
            var name = catalog.find(scope, named);
            if (name.isEmpty()) {
                return;
            }
            names.put(named, name.get());
        }
        transaction.run(() -> store.keep(scope, card.get(), names));
    }
}
