package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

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
    public record Publication(
            UUID eventId,
            Long expectedBoardRevision,
            List<UUID> withdrawnMarketIds,
            Move move,
            List<Move> followed,
            List<FamilyUsed> families,
            List<MainAssignment> mainLines) {
        public Publication {
            withdrawnMarketIds = withdrawnMarketIds == null ? List.of() : List.copyOf(withdrawnMarketIds);
            followed = followed == null ? List.of() : List.copyOf(followed);
            families = families == null ? List.of() : List.copyOf(families);
            mainLines = mainLines == null ? List.of() : List.copyOf(mainLines);
        }

        public Publication(
                UUID eventId,
                Long expectedBoardRevision,
                List<UUID> withdrawnMarketIds,
                Move move,
                List<Move> followed,
                List<FamilyUsed> families) {
            this(eventId, expectedBoardRevision, withdrawnMarketIds, move, followed, families, List.of());
        }

        public Publication(
                UUID eventId,
                Long expectedBoardRevision,
                List<UUID> withdrawnMarketIds,
                Move move,
                List<Move> followed) {
            this(eventId, expectedBoardRevision, withdrawnMarketIds, move, followed, List.of());
        }

        public Publication(UUID eventId, Long expectedBoardRevision, List<UUID> withdrawnMarketIds, Move move) {
            this(eventId, expectedBoardRevision, withdrawnMarketIds, move, List.of());
        }

        /** The move that a trader asked for and those of the main lines that a source moved. */
        public List<Move> moves() {
            return move == null
                    ? followed
                    : Stream.concat(Stream.of(move), followed.stream()).toList();
        }

        public Publication with(Move resolved) {
            return new Publication(
                    eventId, expectedBoardRevision, withdrawnMarketIds, resolved, followed, families, mainLines);
        }

        public Publication assigning(List<MainAssignment> assigned) {
            return new Publication(
                    eventId, expectedBoardRevision, withdrawnMarketIds, move, followed, families, assigned);
        }
    }

    /**
     * A move of the main line, which takes effect only when the calculation is published.
     *
     * @param fromMarketId the current main line, null when the family has none yet
     * @param familyId derived from the market owner's definitions, never taken from the caller
     */
    public record Move(UUID fromMarketId, UUID toMarketId, Long expectedRevision, String familyId) {}

    /**
     * Which market is the main line of a family, stated with the publication so that it takes effect with the prices.
     *
     * @param marketId null until the pointer has been read, and for a family without a configuration or a pointer
     * @param revision of the main-line pointer once this publication is applied
     * @param marketIds markets of the family that the instruction prices, and the main line
     */
    public record MainAssignment(String familyId, UUID marketId, long revision, List<UUID> marketIds) {
        public MainAssignment {
            marketIds = List.copyOf(marketIds);
        }
    }

    /** The configuration of a family of alternate lines that a calculation was made with, and who made it. */
    public record FamilyUsed(UUID templateId, String periodCode, String conditions, long version, String author) {}

    public enum Type {
        SET_MARKET_PRICES(Set.of(MarketChange.Strategy.MANUAL, MarketChange.Strategy.REFERENCE)),
        ADJUST_SELECTION_ODDS(Set.of(MarketChange.Strategy.MANUAL_ONE_SIDE)),
        SET_MODEL_STRATEGY(Set.of(MarketChange.Strategy.MODEL)),
        MOVE_MAIN_LINE(
                Set.of(MarketChange.Strategy.MANUAL, MarketChange.Strategy.REFERENCE, MarketChange.Strategy.MODEL)),
        /** Made by a follow rule only, never asked for by a caller. */
        FOLLOW_SOURCE(Set.of(MarketChange.Strategy.REFERENCE, MarketChange.Strategy.MODEL)),
        /** Restates the main lines on offer because something their families rest on changed. */
        RECALCULATION(Set.of(MarketChange.Strategy.CARRIED, MarketChange.Strategy.MODEL));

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

    /**
     * The same instruction with the lines of its families added. What the caller asked for, and so its hash, stays.
     */
    public Instruction expanded(List<MarketChange> expanded, List<UUID> withdrawnMarketIds, List<FamilyUsed> families) {
        requireOpen();
        if (expanded.size() > MAX_MARKETS) {
            throw Problem.invalid("FAMILY_TOO_LARGE", "An instruction prices at most " + MAX_MARKETS + " markets");
        }
        return new Instruction(
                id,
                idempotencyKey,
                profileId,
                type,
                state,
                actor,
                reason,
                policyVersion,
                expanded,
                requestHash,
                refusalCode,
                generationId,
                prices,
                receivedAt,
                decidedAt,
                new Publication(
                        publication.eventId(),
                        publication.expectedBoardRevision(),
                        withdrawnMarketIds,
                        publication.move(),
                        publication.followed(),
                        families,
                        publication.mainLines()));
    }

    /** The same instruction with what it states about the main lines; what the caller asked for stays. */
    public Instruction assigning(List<MainAssignment> assigned) {
        requireOpen();
        return new Instruction(
                id,
                idempotencyKey,
                profileId,
                type,
                state,
                actor,
                reason,
                policyVersion,
                markets,
                requestHash,
                refusalCode,
                generationId,
                prices,
                receivedAt,
                decidedAt,
                publication.assigning(assigned));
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
        Move move = publication == null ? null : publication.move();
        if ((type == Type.MOVE_MAIN_LINE) != (move != null)
                || move != null
                        && (move.toMarketId() == null
                                || move.expectedRevision() == null
                                || move.expectedRevision() < 0
                                || move.toMarketId().equals(move.fromMarketId())
                                || markets == null
                                || markets.stream()
                                        .noneMatch(change -> change != null
                                                && move.toMarketId().equals(change.marketId())))) {
            throw invalid("A main-line move prices and publishes its target, and names the revision it replaces");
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

    /** The same instruction with the family of its move, as the market owner's definitions give it. */
    public Instruction inFamily(String familyId) {
        Move move = publication.move();
        return new Instruction(
                id,
                idempotencyKey,
                profileId,
                type,
                state,
                actor,
                reason,
                policyVersion,
                markets,
                requestHash,
                refusalCode,
                generationId,
                prices,
                receivedAt,
                decidedAt,
                publication.with(new Move(move.fromMarketId(), move.toMarketId(), move.expectedRevision(), familyId)));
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
            // The family is derived, so it is no part of what the caller asked.
            if (publication.move() != null) {
                fields.add(publication.move().fromMarketId());
                fields.add(publication.move().toMarketId());
                fields.add(publication.move().expectedRevision());
            }
        }
        return RequestHash.of(fields.toArray());
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_INSTRUCTION", message);
    }
}
