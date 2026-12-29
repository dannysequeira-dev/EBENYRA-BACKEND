package com.ebenyra.marketpublication.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The relay sends these facts only where it is switched on. A consumer reads a missing {@code authorityUntil} as no authority. */
public final class OutboxBoardFacts implements BoardFacts {

    private final OutboxWriter outbox;
    private final Duration maxAuthorityAge;

    public OutboxBoardFacts(OutboxWriter outbox, Duration maxAuthorityAge) {
        this.outbox = outbox;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    @Override
    public void changed(Scope scope, UUID eventId, EventBoard board) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId.toString());
        payload.put("intent", board.intent().name());
        payload.put("revision", board.revision());
        payload.put("sportingStatus", board.sportingStatus() == null ? "" : board.sportingStatus());
        payload.put("ownerRevision", board.ownerRevision());
        // Withdrawn or never given authority is stated by leaving it out.
        if (board.observedAt() != null && board.observedAt().isAfter(Instant.EPOCH)) {
            payload.put(
                    "authorityUntil", board.observedAt().plus(maxAuthorityAge).toString());
        }
        outbox.append(
                scope,
                "EventBoardChanged",
                "EventBoard",
                DerivedId.of("event-board", scope.tenantId(), scope.bookId(), eventId),
                board.revision(),
                payload);
    }

    @Override
    public void renewed(Scope scope, UUID eventId, long renewal, EventBoard board) {
        outbox.append(
                scope,
                "EventBoardAuthorityRenewed",
                "EventBoardAuthority",
                DerivedId.of("event-board-authority", scope.tenantId(), scope.bookId(), eventId),
                renewal,
                Map.of(
                        "eventId", eventId.toString(),
                        "boardRevision", board.revision(),
                        "authorityUntil",
                                board.observedAt().plus(maxAuthorityAge).toString()));
    }

    @Override
    public void offered(Scope scope, Change change, PricedMarket price, Offer offer) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("marketId", price.marketId().toString());
        payload.put("profileId", price.profileId().toString());
        payload.put("eventId", price.eventId().toString());
        payload.put("generationId", price.generationId().toString());
        payload.put("priceVersion", offer.version());
        payload.put("boardRevision", offer.boardRevision());
        payload.put("validUntil", offer.validUntil().toString());
        payload.put("cause", offer.cause() == null ? "" : offer.cause());
        payload.put("marketRevision", price.marketRevision());
        payload.put("selections", shown(price.selections()));
        // Stated only for a line, so that a reader can show the members of a family together.
        if (price.line() != null) {
            payload.put("line", price.line());
        }
        if (price.mainMarketId() != null) {
            payload.put("mainMarketId", price.mainMarketId().toString());
        }
        if (price.typing() != null) {
            payload.put("sportId", price.typing().sportId().toString());
            payload.put("templateId", price.typing().templateId().toString());
            payload.put("templateRevision", price.typing().templateRevision());
            payload.put("periodCode", price.typing().periodCode());
        }
        outbox.append(
                scope,
                switch (change) {
                    case OPENED -> "MarketOpened";
                    case RESUMED -> "MarketResumed";
                    case SUSPENDED -> "MarketSuspended";
                    case CLOSED -> "MarketClosed";
                },
                "MarketOffer",
                DerivedId.of("market-offer", scope.tenantId(), scope.bookId(), price.profileId(), price.marketId()),
                offer.revision(),
                payload);
    }

    @Override
    public void mainLine(Scope scope, FamilyMainLine line) {
        outbox.append(
                scope,
                "MainLineAssigned",
                "FamilyMainLine",
                DerivedId.of(
                        "family-main-line",
                        scope.tenantId(),
                        scope.bookId(),
                        line.profileId(),
                        line.eventId(),
                        line.familyId()),
                line.revision(),
                Map.of(
                        "profileId", line.profileId().toString(),
                        "eventId", line.eventId().toString(),
                        "familyId", line.familyId(),
                        "marketId", line.marketId().toString(),
                        "pointerRevision", line.pointerRevision(),
                        "marketIds",
                                line.marketIds().stream().map(UUID::toString).toList(),
                        "revision", line.revision()));
    }

    /** Only what is shown of a selection: never the inputs of its price. */
    private static List<Map<String, Object>> shown(List<PricedMarket.Selection> selections) {
        return selections.stream()
                .map(selection -> Map.<String, Object>of(
                        "key", selection.key(), "american", selection.american(), "decimal", selection.decimal()))
                .toList();
    }
}
