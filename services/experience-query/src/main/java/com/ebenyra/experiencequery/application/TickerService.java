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
    private static final int MARKETS_PER_STEP = 100;
    private static final Duration PASS = Duration.ofSeconds(10);
    // Longer than the life of an offer and than the first read.
    private static final Duration REMEMBERED = Duration.ofDays(7);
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
        boolean somebodys = repriced && (cause == null || cause.isBlank());
        var origin = somebodys ? ticker.origin(scope, offer.generationId()).orElse(null) : null;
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
                        cause == null || cause.isBlank() ? null : cause,
                        origin == null ? null : origin.instructionId(),
                        offer.generationId(),
                        offer.priceVersion(),
                        null,
                        clock.instant(),
                        "VIEW"));
        if (somebodys && origin == null) {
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

    /**
     * Reads the owner's states since shortly before the last one seen and writes what has not been taken. It commits in
     * small steps, each with its position, so that a backlog is worked off and facts are applied between the steps.
     */
    public void read(Scope scope) {
        Instant started = clock.instant();
        Instant since = transaction.readOnly(() -> ticker.readFrom(scope)).orElseGet(() -> started.minus(FIRST_READ));
        long after = 0;
        while (true) {
            // Outside any transaction: a remote read holds no lock.
            var page = feed.transitions(scope, since, after);
            for (List<FeedTransition> step : steps(page)) {
                transaction.run(() -> {
                    ticker.lock(scope);
                    step.forEach(transition -> take(scope, transition));
                    // By the owner's own time, so that the two clocks need not agree.
                    ticker.readUpTo(scope, step.getLast().recordedAt().minus(OVERLAP));
                });
            }
            if (page.size() < TradingFeed.PAGE) {
                transaction.run(() -> ticker.succeeded(scope, started));
                break;
            }
            // A pass that is cut off claims no success; the next one goes on from the position.
            if (clock.instant().isAfter(started.plus(PASS))) {
                break;
            }
            after = page.getLast().sequence();
        }
        prune(scope);
    }

    /** Drops what is older than the ticker keeps. */
    public void prune(Scope scope) {
        transaction.run(() -> {
            ticker.lock(scope);
            ticker.prune(scope, KEPT, clock.instant().minus(REMEMBERED));
        });
    }

    /** Cuts a page where its markets would make one transaction long. */
    private static List<List<FeedTransition>> steps(List<FeedTransition> page) {
        List<List<FeedTransition>> steps = new ArrayList<>();
        List<FeedTransition> step = new ArrayList<>();
        int markets = 0;
        for (FeedTransition transition : page) {
            if (!step.isEmpty() && markets + transition.markets().size() > MARKETS_PER_STEP) {
                steps.add(step);
                step = new ArrayList<>();
                markets = 0;
            }
            step.add(transition);
            markets += transition.markets().size();
        }
        if (!step.isEmpty()) {
            steps.add(step);
        }
        return steps;
    }

    private void take(Scope scope, FeedTransition transition) {
        if (!ticker.take(scope, transition.instructionId(), transition.state(), transition.recordedAt())) {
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
