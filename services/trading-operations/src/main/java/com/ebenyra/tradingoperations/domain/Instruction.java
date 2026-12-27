package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A trader's instruction and where it stands. It is recorded before any price is asked for. CALCULATED means that the
 * pricing owner wrote a generation; nothing is published by it. An instruction that names a publication goes from
 * RECEIVED to PUBLICATION_PENDING and is settled as APPLIED or FAILED by the publication owner.
 *
 * @param publication where to publish what is priced; null when it is only calculated
 * @param refusalCode why it was rejected or failed, only then
 * @param generationId the generation of the calculated prices, only then
 */
public record Instruction(
        UUID id,
        String idempotencyKey,
        UUID profileId,
        Type type,
        State state,
        String actor,
        String reason,
        long policyVersion,
        List<MarketChange> markets,
        String requestHash,
        String refusalCode,
        UUID generationId,
        List<Priced> prices,
        Instant receivedAt,
        Instant decidedAt,
        Publication publication) {

    /** @param withdrawnMarketIds markets published before that this calculation leaves out on purpose */
    public record Publication(UUID eventId, Long expectedBoardRevision, List<UUID> withdrawnMarketIds) {
        public Publication {
            withdrawnMarketIds = withdrawnMarketIds == null ? List.of() : List.copyOf(withdrawnMarketIds);
        }
    }

    public enum Type {
        SET_MARKET_PRICES(Set.of(MarketChange.Strategy.MANUAL, MarketChange.Strategy.REFERENCE)),
        ADJUST_SELECTION_ODDS(Set.of(MarketChange.Strategy.MANUAL_ONE_SIDE)),
        SET_MODEL_STRATEGY(Set.of(MarketChange.Strategy.MODEL));

        private final Set<MarketChange.Strategy> strategies;

        Type(Set<MarketChange.Strategy> strategies) {
            this.strategies = strategies;
        }
    }

    public enum State {
        RECEIVED,
        CALCULATED,
        REJECTED,
        PUBLICATION_PENDING,
        APPLIED,
        FAILED
    }

    private static final int MAX_MARKETS = 50;
    private static final int MAX_SELECTIONS = 200;

    public Instruction {
        markets = List.copyOf(markets);
        prices = List.copyOf(prices);
    }

    public static Instruction received(
            UUID id,
            String idempotencyKey,
            UUID profileId,
            Type type,
            String actor,
            String reason,
            Long policyVersion,
            List<MarketChange> markets,
            Instant now,
            Publication publication) {
        if (publication != null
                && (publication.eventId() == null
                        || publication.expectedBoardRevision() == null
                        || publication.withdrawnMarketIds().size() > MAX_MARKETS)) {
            throw invalid("A publication names the event and the board revision that was seen");
        }
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
        }
        if (profileId == null || type == null || policyVersion == null || markets == null || markets.isEmpty()) {
            throw invalid("An instruction names its type, profile, policy version and markets");
        }
        if (markets.size() > MAX_MARKETS
                || markets.stream().anyMatch(java.util.Objects::isNull)
                || type == Type.ADJUST_SELECTION_ODDS
                        && (markets.size() != 1
                                || markets.getFirst().selections().stream()
                                                .filter(odds -> odds.american() != null)
                                                .count()
                                        != 1)) {
            throw invalid("Too many markets or selections for this instruction");
        }
        Set<UUID> seen = new HashSet<>();
        for (MarketChange change : markets) {
            if (change.marketId() == null
                    || !seen.add(change.marketId())
                    || change.marketRevision() == null
                    || change.expectedVersion() == null
                    || change.expectedVersion() < 0
                    || change.strategy() == null
                    || !type.strategies.contains(change.strategy())
                    || !bounded(change)) {
                throw invalid("Each market appears once, with its revision, expected price version and a strategy of"
                        + " the instruction type");
            }
        }
        return new Instruction(
                id,
                idempotencyKey,
                profileId,
                type,
                State.RECEIVED,
                actor,
                reason,
                policyVersion,
                markets,
                hash(profileId, type, reason, policyVersion, markets, publication),
                null,
                null,
                List.of(),
                now,
                null,
                publication);
    }

    /** What is kept for ever is bounded; the pricing owner judges the values. */
    private static boolean bounded(MarketChange change) {
        return !change.selections().isEmpty()
                && change.selections().size() <= MAX_SELECTIONS
                && change.selections().stream()
                        .allMatch(
                                odds -> text(odds.key(), 200) && (odds.american() == null || text(odds.american(), 12)))
                && (change.source() == null || text(change.source(), 200))
                && (change.quotedLine() == null || text(change.quotedLine(), 40));
    }

    private static boolean text(String value, int most) {
        return value != null && value.length() <= most && value.chars().noneMatch(Character::isISOControl);
    }

    public Instruction calculated(UUID generation, List<Priced> written, Instant now) {
        requireOpen();
        State next = publication == null ? State.CALCULATED : State.PUBLICATION_PENDING;
        return decided(next, null, generation, written, now);
    }

    public Instruction applied() {
        requirePending();
        return decided(State.APPLIED, null, generationId, prices, decidedAt);
    }

    public Instruction failed(String code) {
        requirePending();
        return decided(State.FAILED, code, generationId, prices, decidedAt);
    }

    private void requirePending() {
        if (state != State.PUBLICATION_PENDING) {
            throw Problem.conflict("ALREADY_DECIDED", "The instruction is not waiting for its publication");
        }
    }

    public Instruction rejected(String code, Instant now) {
        requireOpen();
        return decided(State.REJECTED, code, null, List.of(), now);
    }

    private Instruction decided(State next, String code, UUID generation, List<Priced> written, Instant now) {
        return new Instruction(
                id,
                idempotencyKey,
                profileId,
                type,
                next,
                actor,
                reason,
                policyVersion,
                markets,
                requestHash,
                code,
                generation,
                written,
                receivedAt,
                now,
                publication);
    }

    private void requireOpen() {
        if (state != State.RECEIVED) {
            throw Problem.conflict("ALREADY_DECIDED", "The instruction is already decided");
        }
    }

    private static String hash(
            UUID profileId,
            Type type,
            String reason,
            long policyVersion,
            List<MarketChange> markets,
            Publication publication) {
        List<Object> fields = new ArrayList<>(List.of(profileId, type, reason, policyVersion, markets.size()));
        for (MarketChange change : markets) {
            fields.add(change.marketId());
            fields.add(change.marketRevision());
            fields.add(change.strategy());
            fields.add(change.expectedVersion());
            fields.add(change.modelId());
            fields.add(change.modelVersion());
            fields.add(change.source());
            fields.add(change.quotedAt());
            fields.add(change.quotedLine());
            fields.add(change.redistribute());
            fields.add(change.selections().size());
            change.selections().forEach(odds -> {
                fields.add(odds.key());
                fields.add(odds.american());
            });
        }
        // Only when there is one, so that instructions recorded before keep their hash.
        if (publication != null) {
            fields.add(publication.eventId());
            fields.add(publication.expectedBoardRevision());
            fields.add(publication.withdrawnMarketIds().size());
            fields.addAll(publication.withdrawnMarketIds());
        }
        return RequestHash.of(fields.toArray());
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_INSTRUCTION", message);
    }
}
