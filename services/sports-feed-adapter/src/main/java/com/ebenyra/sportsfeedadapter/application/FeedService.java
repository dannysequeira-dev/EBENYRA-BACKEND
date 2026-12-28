package com.ebenyra.sportsfeedadapter.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.sportsfeedadapter.application.port.FeedFacts;
import com.ebenyra.sportsfeedadapter.application.port.FeedStore;
import com.ebenyra.sportsfeedadapter.application.port.MarketDefinitions;
import com.ebenyra.sportsfeedadapter.domain.FeedMapping;
import com.ebenyra.sportsfeedadapter.domain.Proposal;
import com.ebenyra.sportsfeedadapter.domain.Receipt;
import com.ebenyra.sportsfeedadapter.domain.StreamState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Accepts provider proposals. A message is recorded with its sequence before it is acknowledged; every refusal is
 * kept and nothing is applied from it.
 */
public class FeedService {

    private static final Duration QUOTA_WINDOW = Duration.ofMinutes(1);

    private final FeedStore store;
    private final FeedFacts facts;
    private final MarketDefinitions markets;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Proposal.Limits limits;
    private final int quota;

    /** @param quota accepted messages of one provider in one book per minute */
    public FeedService(
            FeedStore store,
            FeedFacts facts,
            MarketDefinitions markets,
            UnitOfWork transaction,
            Clock clock,
            Proposal.Limits limits,
            int quota) {
        this.store = store;
        this.facts = facts;
        this.markets = markets;
        this.transaction = transaction;
        this.clock = clock;
        this.limits = limits;
        this.quota = quota;
    }

    public enum Kind {
        ACCEPTED_FOR_PROCESSING,
        DUPLICATE
    }

    public record Answer(Kind kind, Receipt receipt) {}

    /**
     * @param lastAcceptedAt null before the first accepted message
     * @param idle nothing was accepted within the longest life of a quote, so nothing current rests on the stream
     */
    public record Health(long lastSequence, String cursor, boolean gap, Instant lastAcceptedAt, boolean idle) {}

    private static final int MAX_SNAPSHOT = 500;

    public Answer submit(Scope scope, Proposal proposal) {
        return handle(scope, proposal);
    }

    /**
     * A full snapshot: every mapped market of the stream at one watermark. The stream continues from it. A repeat of an
     * accepted snapshot answers with its receipts.
     */
    public List<Answer> snapshot(Scope scope, String providerId, long watermark, List<Proposal> proposals) {
        if (proposals.isEmpty() || proposals.size() > MAX_SNAPSHOT) {
            throw Problem.invalid("INVALID_SNAPSHOT", "A snapshot has between 1 and 500 markets");
        }
        String streamId = proposals.getFirst().streamId();
        Set<String> markets = new HashSet<>();
        for (Proposal proposal : proposals) {
            if (!proposal.providerId().equals(providerId)
                    || !proposal.streamId().equals(streamId)
                    || proposal.sequence() != watermark
                    || !markets.add(proposal.externalEventId() + " " + proposal.externalMarketId())) {
                throw Problem.invalid("INVALID_SNAPSHOT", "A snapshot states each market once, at its watermark");
            }
        }
        try {
            return transaction.call(() -> {
                StreamState state = store.lock(scope, providerId, streamId);
                List<Receipt> known = new ArrayList<>();
                for (Proposal proposal : proposals) {
                    store.byMessage(scope, providerId, streamId, proposal.messageId())
                            .ifPresent(receipt -> known.add(same(receipt, proposal)));
                }
                if (known.size() == proposals.size()) {
                    return known.stream()
                            .map(receipt -> new Answer(Kind.DUPLICATE, receipt))
                            .toList();
                }
                if (!known.isEmpty()) {
                    throw Problem.conflict("IDENTITY_CONFLICT", "A snapshot states new messages");
                }
                if (watermark <= state.lastSequence()) {
                    throw Problem.conflict("STALE_SEQUENCE", "The snapshot is older than the stream");
                }
                if (!markets.containsAll(store.mappedMarkets(scope, providerId, streamId))) {
                    throw Problem.conflict("INCOMPLETE_SNAPSHOT", "A snapshot states every mapped market");
                }
                // A snapshot that jumps over messages records that they were missed.
                StreamState before = state.lastSequence() > 0 && watermark > state.lastSequence() + 1
                        ? degrade(scope, providerId, streamId, state, watermark)
                        : state;
                List<Answer> answers = proposals.stream()
                        .map(proposal -> accept(scope, proposal))
                        .toList();
                advance(
                        scope,
                        providerId,
                        streamId,
                        before,
                        watermark,
                        proposals.getLast().cursor());
                return answers;
            });
        } catch (Problem refused) {
            refuse(scope, proposals.getFirst(), refused);
            throw refused;
        }
    }

    /** A source that sent something unreadable: its stream is unhealthy until the next message is accepted. */
    public void unreadable(Scope scope, String providerId, String streamId) {
        transaction.run(() -> {
            StreamState state = store.lock(scope, providerId, streamId);
            degrade(scope, providerId, streamId, state, state.lastSequence() + 1);
        });
    }

    /** Registers the next version of a mapping after the market owner confirms a complete defined market. */
    public FeedMapping register(Scope scope, FeedMapping mapping, String actor, String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        Proposal.requireIdentifier(mapping.providerId());
        Proposal.requireIdentifier(mapping.streamId());
        Proposal.requireIdentifier(mapping.externalEventId());
        Proposal.requireIdentifier(mapping.externalMarketId());
        mapping.selections().keySet().forEach(Proposal::requireIdentifier);
        if (mapping.ended()) {
            return retire(scope, mapping, actor, reason);
        }
        if (mapping.marketId() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A mapping names its market");
        }
        MarketDefinitions.Market market = markets.find(scope.tenantId(), scope.bookId(), mapping.marketId())
                .orElseThrow(Problem::notFound);
        if (!"DEFINED".equals(market.state()) || market.revision() != mapping.marketRevision()) {
            throw Problem.conflict("MARKET_CHANGED", "The market is not defined at that revision");
        }
        mapping.requireComplete(market.selectionKeys());
        FeedMapping pinned = new FeedMapping(
                mapping.providerId(),
                mapping.streamId(),
                mapping.externalEventId(),
                mapping.externalMarketId(),
                mapping.version(),
                mapping.marketId(),
                market.revision(),
                market.eventId(),
                market.eventRevision(),
                mapping.selections(),
                mapping.following(),
                null);
        return transaction.call(() -> {
            int latest = store.mapping(
                            scope,
                            pinned.providerId(),
                            pinned.streamId(),
                            pinned.externalEventId(),
                            pinned.externalMarketId())
                    .map(FeedMapping::version)
                    .orElse(0);
            if (pinned.version() != latest + 1 || !store.insert(scope, pinned, actor, reason)) {
                throw Problem.conflict("VERSION_CONFLICT", "The mapping has another latest version");
            }
            return pinned;
        });
    }

    /** Appends the next version as ended. The market is not asked: a mapping of an archived market is ended too. */
    private FeedMapping retire(Scope scope, FeedMapping request, String actor, String reason) {
        return transaction.call(() -> {
            store.lock(scope, request.providerId(), request.streamId());
            FeedMapping latest = store.mapping(
                            scope,
                            request.providerId(),
                            request.streamId(),
                            request.externalEventId(),
                            request.externalMarketId())
                    .orElseThrow(Problem::notFound);
            FeedMapping ended = latest.retiredAs(request.version());
            if (latest.ended()
                    || request.version() != latest.version() + 1
                    || !store.insert(scope, ended, actor, reason)) {
                throw Problem.conflict("VERSION_CONFLICT", "The mapping has another latest version");
            }
            return ended;
        });
    }

    public Receipt receipt(Scope scope, String providerId, UUID receiptId) {
        Receipt receipt =
                transaction.readOnly(() -> store.byId(scope, receiptId).orElseThrow(Problem::notFound));
        if (providerId != null && !receipt.proposal().providerId().equals(providerId)) {
            throw Problem.notFound();
        }
        return receipt;
    }

    public List<Receipt> current(Scope scope, UUID marketId) {
        return transaction.readOnly(() -> store.current(scope, marketId, false, clock.instant(), 20));
    }

    /** What moves the main line around an anchor market. A reader of the anchor's own line never sees these. */
    public List<Receipt> currentLines(Scope scope, UUID anchorMarketId) {
        return transaction.readOnly(() -> store.current(scope, anchorMarketId, true, clock.instant(), 20));
    }

    public Health health(Scope scope, String providerId, String streamId) {
        return transaction.readOnly(() -> {
            StreamState state = store.stream(scope, providerId, streamId).orElseThrow(Problem::notFound);
            Instant last = store.lastAccepted(scope, providerId, streamId).orElse(null);
            boolean idle = last == null || last.isBefore(clock.instant().minus(limits.maxLifetime()));
            return new Health(state.lastSequence(), state.cursor(), state.gap(), last, idle);
        });
    }

    private Answer handle(Scope scope, Proposal proposal) {
        String provider = proposal.providerId();
        String stream = proposal.streamId();
        try {
            Outcome outcome = transaction.call(() -> {
                StreamState state = store.lock(scope, provider, stream);
                var known = store.byMessage(scope, provider, stream, proposal.messageId());
                if (known.isPresent()) {
                    return new Outcome(new Answer(Kind.DUPLICATE, same(known.get(), proposal)), false);
                }
                return switch (state.step(proposal.sequence())) {
                    case STALE -> throw Problem.conflict("STALE_SEQUENCE", "The sequence is not newer");
                    case GAP -> {
                        degrade(scope, provider, stream, state, proposal.sequence());
                        yield new Outcome(null, true);
                    }
                    case ACCEPT -> {
                        Answer answer = accept(scope, proposal);
                        advance(scope, provider, stream, state, proposal.sequence(), proposal.cursor());
                        yield new Outcome(answer, false);
                    }
                };
            });
            // Thrown after the commit, so that the gap stays recorded.
            if (outcome.gap()) {
                throw Problem.conflict("SEQUENCE_GAP", "Messages are missing: resume or send a full snapshot");
            }
            return outcome.answer();
        } catch (Problem refused) {
            refuse(scope, proposal, refused);
            throw refused;
        }
    }

    private record Outcome(Answer answer, boolean gap) {}

    /** Keeps the refusal. A newer message that was not accepted is missing, so its stream is no longer healthy. */
    private void refuse(Scope scope, Proposal proposal, Problem refused) {
        transaction.run(() -> {
            String provider = proposal.providerId();
            String stream = proposal.streamId();
            // A stream without a mapping gets no row and no fact: any name can be sent.
            if (!"IDENTITY_CONFLICT".equals(refused.code())
                    && !store.mappedMarkets(scope, provider, stream).isEmpty()) {
                StreamState state = store.lock(scope, provider, stream);
                degrade(scope, provider, stream, state, proposal.sequence());
            }
            store.refused(scope, provider, stream, proposal.messageId(), proposal.hash(), refused.code(), quota);
        });
    }

    private StreamState degrade(Scope scope, String providerId, String streamId, StreamState state, long sequence) {
        StreamState next = state.missing(sequence);
        if (!next.equals(state)) {
            store.save(scope, providerId, streamId, next);
            if (!state.gap()) {
                facts.degraded(scope, providerId, streamId, next);
            }
        }
        return next;
    }

    private void advance(
            Scope scope, String providerId, String streamId, StreamState state, long sequence, String cursor) {
        StreamState next = state.accepted(sequence, cursor);
        store.save(scope, providerId, streamId, next);
        if (state.gap() && !next.gap()) {
            facts.recovered(scope, providerId, streamId, next);
        }
    }

    private static Receipt same(Receipt receipt, Proposal proposal) {
        if (!receipt.payloadHash().equals(proposal.hash())) {
            throw Problem.conflict("IDENTITY_CONFLICT", "The message was sent with another content");
        }
        return receipt;
    }

    /** Inside the transaction that holds the stream. */
    private Answer accept(Scope scope, Proposal proposal) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        proposal.requireFresh(now, limits);
        if (store.acceptedSince(scope, proposal.providerId(), now.minus(QUOTA_WINDOW)) >= quota) {
            throw Problem.conflict("QUOTA_EXCEEDED", "The provider sent more than its quota");
        }
        FeedMapping mapping = store.mapping(
                        scope,
                        proposal.providerId(),
                        proposal.streamId(),
                        proposal.externalEventId(),
                        proposal.externalMarketId())
                .filter(found -> !found.ended())
                .orElseThrow(() -> Problem.conflict("UNMAPPED_MARKET", "No mapping names this market"));
        if (mapping.following() != (proposal.mainLine() != null)) {
            throw Problem.conflict("LINE_MISMATCH", "A line is stated exactly for a mapping that follows the line");
        }
        Receipt receipt = new Receipt(
                UUID.randomUUID(),
                proposal,
                proposal.hash(),
                mapping.marketId(),
                mapping.marketRevision(),
                mapping.version(),
                mapping.map(proposal),
                now);
        store.insert(scope, receipt, mapping.following());
        facts.accepted(scope, receipt);
        return new Answer(Kind.ACCEPTED_FOR_PROCESSING, receipt);
    }
}
