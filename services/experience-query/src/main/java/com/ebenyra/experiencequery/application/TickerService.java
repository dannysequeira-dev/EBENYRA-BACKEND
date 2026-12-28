package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.TickerStore;
import com.ebenyra.experiencequery.application.port.TradingFeed;
import com.ebenyra.experiencequery.domain.FeedTransition;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.experiencequery.domain.TickerEntry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Writes the staff ticker: what the trading owner recorded, and what of the published offers changed. An actor is named
 * only for a new price version, by the instruction that made its generation; nothing is guessed.
 */
public class TickerService {

    /** Above the 5 s transaction timeout of the owner: a state recorded that long before the last read is in it. */
    private static final Duration OVERLAP = Duration.ofSeconds(10);

    private static final Duration FIRST_READ = Duration.ofDays(1);
    private static final int MOST_PAGES = 50;
    private static final int KEPT = 10_000;

    private final TickerStore ticker;
    private final TradingFeed feed;
    private final UnitOfWork transaction;
    private final Clock clock;

    public TickerService(TickerStore ticker, TradingFeed feed, UnitOfWork transaction, Clock clock) {
        this.ticker = ticker;
        this.feed = feed;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Within the transaction that applies the fact to the view. */
    void published(Scope scope, OfferRow offer, String cause) {
        ticker.lock(scope);
        var last = ticker.published(scope, offer.profileId(), offer.marketId());
        boolean repriced =
                last.map(held -> held.priceVersion() != offer.priceVersion()).orElse(true);
        var now = new TickerStore.Published(offer.priceVersion(), offer.state(), offer.line(), offer.selections());
        ticker.keepPublished(scope, offer.profileId(), offer.marketId(), now);
        if (last.filter(held -> Objects.equals(held.state(), now.state())
                        && Objects.equals(held.line(), now.line())
                        && held.odds().equals(now.odds()))
                .isPresent()) {
            return;
        }
        var origin = repriced ? ticker.origin(scope, offer.generationId()).orElse(null) : null;
        var from = origin == null ? null : from(origin, offer.marketId());
        var before = from != null && from.movedFrom() != null
                ? ticker.published(scope, offer.profileId(), from.movedFrom()).or(() -> last)
                : last;
        long sequence = ticker.append(
                scope,
                new TickerEntry(
                        0,
                        TickerEntry.Kind.PUBLISHED,
                        offer.eventId(),
                        offer.profileId(),
                        offer.marketId(),
                        before.map(TickerStore.Published::line).orElse(null),
                        offer.line(),
                        before.map(TickerStore.Published::odds).orElse(List.of()),
                        offer.selections(),
                        offer.state(),
                        null,
                        null,
                        from == null ? null : from.source(),
                        from == null ? null : from.strategy(),
                        origin == null ? null : origin.actor(),
                        origin == null ? null : origin.reason(),
                        cause,
                        origin == null ? null : origin.instructionId(),
                        offer.generationId(),
                        offer.priceVersion(),
                        null,
                        clock.instant(),
                        "VIEW"));
        if (repriced && origin == null) {
            ticker.await(
                    scope,
                    offer.generationId(),
                    new TickerStore.Awaiting(sequence, offer.eventId(), offer.profileId(), offer.marketId()));
        }
    }

    /** Within the transaction that opens a rebuilt view: what was published meanwhile is not known. */
    void restart(Scope scope) {
        ticker.lock(scope);
        ticker.restart(scope);
        ticker.append(
                scope,
                new TickerEntry(
                        0,
                        TickerEntry.Kind.GAP,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        "VIEW_REBUILT",
                        null,
                        null,
                        null,
                        null,
                        clock.instant(),
                        "VIEW"));
    }

    /** Reads the owner's states since shortly before the last read, and writes what it has not taken before. */
    public void read(Scope scope) {
        Instant started = clock.instant();
        Instant since = transaction.readOnly(() -> ticker.readFrom(scope)).orElseGet(() -> started.minus(FIRST_READ));
        List<FeedTransition> all = new ArrayList<>();
        long after = 0;
        for (int page = 0; page < MOST_PAGES; page++) {
            // Outside any transaction: a remote read holds no lock.
            var read = feed.transitions(scope, since, after);
            all.addAll(read);
            if (read.size() < TradingFeed.PAGE) {
                break;
            }
            after = read.getLast().sequence();
        }
        // A read that was cut off goes on from the last state it saw.
        Instant reached = all.size() < MOST_PAGES * TradingFeed.PAGE
                ? started
                : all.getLast().recordedAt();
        transaction.run(() -> {
            ticker.lock(scope);
            all.forEach(transition -> take(scope, transition));
            ticker.prune(scope, KEPT);
            ticker.readUpTo(scope, reached.minus(OVERLAP), started);
        });
    }

    private void take(Scope scope, FeedTransition transition) {
        if (!ticker.take(scope, transition.instructionId(), transition.state())) {
            return;
        }
        boolean calculated =
                transition.state().equals("CALCULATED") || transition.state().equals("PUBLICATION_PENDING");
        if (transition.generationId() != null && calculated) {
            attribute(scope, transition);
        }
        // What applied is told by the published entry.
        if (transition.state().equals("APPLIED")) {
            return;
        }
        for (var market : transition.markets()) {
            if (calculated && !market.priced()) {
                continue;
            }
            var before = ticker.published(
                    scope, transition.profileId(), market.movedFrom() == null ? market.marketId() : market.movedFrom());
            ticker.append(
                    scope,
                    new TickerEntry(
                            0,
                            calculated ? TickerEntry.Kind.CALCULATED : TickerEntry.Kind.INSTRUCTION,
                            market.eventId() != null ? market.eventId() : transition.eventId(),
                            transition.profileId(),
                            market.marketId(),
                            before.map(TickerStore.Published::line).orElse(null),
                            calculated ? market.line() : null,
                            before.map(TickerStore.Published::odds).orElse(List.of()),
                            calculated ? market.odds() : List.of(),
                            null,
                            transition.state(),
                            transition.code(),
                            market.source(),
                            market.strategy(),
                            transition.actor(),
                            transition.reason(),
                            null,
                            transition.instructionId(),
                            transition.generationId(),
                            null,
                            null,
                            transition.recordedAt(),
                            "OWNER"));
        }
    }

    /** Keeps who made the generation and tells it for the published entries that came first. */
    private void attribute(Scope scope, FeedTransition transition) {
        var origin = new TickerStore.Origin(
                transition.instructionId(),
                transition.actor(),
                transition.reason(),
                transition.markets().stream()
                        .map(market -> new TickerStore.From(
                                market.marketId(), market.strategy(), market.source(), market.movedFrom()))
                        .toList());
        ticker.keepOrigin(scope, transition.generationId(), origin);
        for (var awaiting : ticker.claim(scope, transition.generationId())) {
            var from = from(origin, awaiting.marketId());
            var before = from == null || from.movedFrom() == null
                    ? java.util.Optional.<TickerStore.Published>empty()
                    : ticker.published(scope, awaiting.profileId(), from.movedFrom());
            ticker.append(
                    scope,
                    new TickerEntry(
                            0,
                            TickerEntry.Kind.ATTRIBUTION,
                            awaiting.eventId(),
                            awaiting.profileId(),
                            awaiting.marketId(),
                            before.map(TickerStore.Published::line).orElse(null),
                            null,
                            before.map(TickerStore.Published::odds).orElse(List.of()),
                            List.of(),
                            null,
                            null,
                            null,
                            from == null ? null : from.source(),
                            from == null ? null : from.strategy(),
                            origin.actor(),
                            origin.reason(),
                            null,
                            origin.instructionId(),
                            transition.generationId(),
                            null,
                            awaiting.sequence(),
                            transition.recordedAt(),
                            "OWNER"));
        }
    }

    private static TickerStore.From from(TickerStore.Origin origin, UUID marketId) {
        return origin.markets().stream()
                .filter(market -> market.marketId().equals(marketId))
                .findFirst()
                .orElse(null);
    }
}
