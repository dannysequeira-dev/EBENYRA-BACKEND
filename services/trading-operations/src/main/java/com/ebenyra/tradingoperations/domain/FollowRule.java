package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One version of the rule by which the markets of a profile on an event follow a source. It names every market it
 * controls, so that nothing is priced or withdrawn without having been asked for.
 */
public record FollowRule(
        UUID profileId,
        UUID eventId,
        long version,
        boolean active,
        Source source,
        List<Controlled> markets,
        long policyVersion,
        String actor,
        String reason,
        Instant expiresAt,
        Instant recordedAt) {

    private static final int MAX_MARKETS = 50;
    private static final int MAX_SELECTIONS = 200;

    public enum Kind {
        PROVIDER,
        BOOK
    }

    /** A stream of a provider, or a profile of a book of the same tenant on its event. */
    public record Source(Kind kind, String providerId, String streamId, UUID bookId, UUID profileId, UUID eventId) {}

    /**
     * How far a provider may take a main line by itself. There is no default: a rule that follows a line says it.
     *
     * @param largestStep the furthest one message may move the main line from where it is
     */
    public record LineBounds(String lowest, String highest, String largestStep) {
        private static final BigDecimal QUARTER = new BigDecimal("0.25");

        boolean wellFormed() {
            BigDecimal low = number(lowest);
            BigDecimal high = number(highest);
            BigDecimal step = number(largestStep);
            return low != null && high != null && step != null && low.compareTo(high) <= 0 && step.signum() > 0;
        }

        /** Whether a main line may move from where it is to the stated line. */
        public boolean permits(String from, String to) {
            BigDecimal target = number(to);
            BigDecimal current = number(from);
            return target != null
                    && current != null
                    && target.remainder(QUARTER).signum() == 0
                    && target.compareTo(number(lowest)) >= 0
                    && target.compareTo(number(highest)) <= 0
                    && target.subtract(current).abs().compareTo(number(largestStep)) <= 0;
        }

        private static BigDecimal number(String value) {
            return value != null && value.matches("-?(0|[1-9][0-9]{0,3})(\\.[0-9]{1,2})?")
                    ? new BigDecimal(value)
                    : null;
        }
    }

    /**
     * A controlled market. It takes its prices from the source, or, when a model is named, has them calculated by that
     * model whenever the source moves.
     *
     * @param sourceMarketId the market of the followed book, only for a market that takes a book's prices
     * @param selectionKeys what the model is asked for, only for a model market
     */
    public record Controlled(
            UUID marketId,
            Integer marketRevision,
            UUID sourceMarketId,
            UUID modelId,
            Integer modelVersion,
            List<String> selectionKeys,
            Boolean followsLine,
            LineBounds bounds) {
        public Controlled {
            selectionKeys = selectionKeys == null ? List.of() : List.copyOf(selectionKeys);
        }

        public boolean modelled() {
            return modelId != null;
        }

        /** Whether the market is an anchor for a main line that the provider moves. */
        public boolean following() {
            return Boolean.TRUE.equals(followsLine);
        }
    }

    public FollowRule {
        markets = markets == null ? List.of() : List.copyOf(markets);
    }

    public boolean follows(Instant now) {
        return active && expiresAt.isAfter(now);
    }

    /** Refuses a rule that does not say completely what it controls and where from. */
    public void requireWellFormed() {
        if (source == null || source.kind() == null || markets.isEmpty() || markets.size() > MAX_MARKETS) {
            throw invalid("A rule names its source and between 1 and 50 markets");
        }
        boolean book = source.kind() == Kind.BOOK;
        if (book
                ? source.bookId() == null || source.profileId() == null || source.eventId() == null
                : !identifier(source.providerId()) || !identifier(source.streamId())) {
            throw invalid("A provider source names provider and stream, a book source its book, profile and event");
        }
        Set<UUID> seen = new HashSet<>();
        for (Controlled market : markets) {
            boolean modelled = market.modelled();
            if (market.marketId() == null
                    || !seen.add(market.marketId())
                    || market.marketRevision() == null
                    || modelled != (market.modelVersion() != null)
                    || modelled == market.selectionKeys().isEmpty()
                    || market.selectionKeys().size() > MAX_SELECTIONS
                    || market.selectionKeys().stream().anyMatch(key -> key.length() > 200)
                    || (market.sourceMarketId() != null) != (book && !modelled)
                    || market.following() && (book || modelled)
                    || market.following() != (market.bounds() != null)
                    || market.following() && !market.bounds().wellFormed()) {
                throw invalid("Each market appears once, with its revision and either the source or a model");
            }
        }
        if (markets.stream().allMatch(Controlled::modelled)) {
            throw invalid("At least one market takes the source's prices");
        }
        if (markets.stream()
                        .filter(Controlled::modelled)
                        .map(market -> market.modelId() + "/" + market.modelVersion())
                        .distinct()
                        .count()
                > 1) {
            throw invalid("One rule uses one model version");
        }
    }

    private static boolean identifier(String value) {
        return Objects.requireNonNullElse(value, "").matches("[A-Za-z0-9._:-]{1,100}");
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_RULE", message);
    }
}
