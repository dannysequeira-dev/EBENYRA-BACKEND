package com.ebenyra.sportsfeedadapter.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One normalized odds proposal of a provider, contract version 1, whatever transport brought it. It names the
 * provider's own events, markets and selections; nothing in it is an identity of EBENYRA.
 */
public record Proposal(
        int schemaVersion,
        String providerId,
        String streamId,
        String messageId,
        long sequence,
        String cursor,
        Instant observedAt,
        Instant expiresAt,
        String externalEventId,
        String externalMarketId,
        OddsFormat oddsFormat,
        List<Selection> selections,
        String reason,
        String mainLine) {

    /** A message of schema version 1, which states no line. */
    public Proposal(
            int schemaVersion,
            String providerId,
            String streamId,
            String messageId,
            long sequence,
            String cursor,
            Instant observedAt,
            Instant expiresAt,
            String externalEventId,
            String externalMarketId,
            OddsFormat oddsFormat,
            List<Selection> selections,
            String reason) {
        this(
                schemaVersion,
                providerId,
                streamId,
                messageId,
                sequence,
                cursor,
                observedAt,
                expiresAt,
                externalEventId,
                externalMarketId,
                oddsFormat,
                selections,
                reason,
                null);
    }

    public enum OddsFormat {
        AMERICAN,
        DECIMAL
    }

    public record Selection(String externalSelectionId, String odds) {}

    /** The versioned freshness bounds of the sandbox. */
    public record Limits(Duration maxLifetime, Duration maxSkew) {}

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern AMERICAN = Pattern.compile("[+-][1-9][0-9]{2,6}");
    private static final Pattern DECIMAL = Pattern.compile("(?!1(\\.0+)?$)[1-9][0-9]{0,6}(\\.[0-9]{1,6})?");
    private static final Pattern LINE = Pattern.compile("-?(0|[1-9][0-9]{0,3})(\\.[0-9]{1,2})?");
    private static final long MAX_SEQUENCE = 1_000_000_000_000_000L;
    private static final int MAX_SELECTIONS = 200;

    public Proposal {
        if (schemaVersion != 1 && schemaVersion != 2) {
            throw invalid("Only schema versions 1 and 2 are accepted");
        }
        // Version 2 is version 1 with the line that the provider has its main market at now.
        if (schemaVersion == 1
                ? mainLine != null
                : mainLine == null || !LINE.matcher(mainLine).matches()) {
            throw invalid("Schema version 2 states the main line, and version 1 does not");
        }
        for (String identifier :
                new String[] {providerId, streamId, messageId, cursor, externalEventId, externalMarketId}) {
            requireIdentifier(identifier);
        }
        if (sequence < 1 || sequence > MAX_SEQUENCE) {
            throw invalid("The sequence is a positive number");
        }
        if (observedAt == null || expiresAt == null || !expiresAt.isAfter(observedAt)) {
            throw invalid("A proposal expires after it was observed");
        }
        if (oddsFormat == null || selections == null || selections.isEmpty() || selections.size() > MAX_SELECTIONS) {
            throw invalid("A proposal states its odds format and every selection of the market");
        }
        Set<String> seen = new HashSet<>();
        Pattern odds = oddsFormat == OddsFormat.AMERICAN ? AMERICAN : DECIMAL;
        for (Selection selection : selections) {
            if (selection == null
                    || selection.externalSelectionId() == null
                    || !IDENTIFIER.matcher(selection.externalSelectionId()).matches()
                    || !seen.add(selection.externalSelectionId())
                    || selection.odds() == null
                    || !odds.matcher(selection.odds()).matches()) {
                throw invalid("Each selection appears once with odds of the stated format");
            }
        }
        List<Selection> ordered = new ArrayList<>(selections);
        ordered.sort(Comparator.comparing(Selection::externalSelectionId));
        selections = List.copyOf(ordered);
        if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
            throw invalid("A reason of at most 500 characters is required");
        }
    }

    public static void requireIdentifier(String identifier) {
        if (identifier == null || !IDENTIFIER.matcher(identifier).matches()) {
            throw invalid("An identifier has 1 to 100 letters, digits or . _ : -");
        }
    }

    /** Refused when observed in the future, expired or valid for longer than the policy allows. */
    public void requireFresh(Instant now, Limits limits) {
        if (observedAt.isAfter(now.plus(limits.maxSkew()))) {
            throw Problem.conflict("FUTURE_PROPOSAL", "The proposal was observed in the future");
        }
        if (!expiresAt.isAfter(now)) {
            throw Problem.conflict("EXPIRED_PROPOSAL", "The proposal has expired");
        }
        if (Duration.between(observedAt, expiresAt).compareTo(limits.maxLifetime()) > 0) {
            throw Problem.conflict("LIFETIME_TOO_LONG", "The proposal lives longer than the policy allows");
        }
    }

    /** The content of the message; equal content has one hash whatever order the selections came in. */
    public String hash() {
        List<Object> fields = new ArrayList<>(List.of(
                schemaVersion,
                providerId,
                streamId,
                messageId,
                sequence,
                cursor,
                observedAt,
                expiresAt,
                externalEventId,
                externalMarketId,
                oddsFormat,
                reason,
                selections.size()));
        selections.forEach(selection -> {
            fields.add(selection.externalSelectionId());
            fields.add(selection.odds());
        });
        // Only when stated, so that messages of version 1 keep their hash.
        if (mainLine != null) {
            fields.add(mainLine);
        }
        return RequestHash.of(fields.toArray());
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_PROPOSAL", message);
    }
}
