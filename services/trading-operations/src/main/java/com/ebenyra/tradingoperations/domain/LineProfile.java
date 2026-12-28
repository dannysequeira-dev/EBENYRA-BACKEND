package com.ebenyra.tradingoperations.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.UUID;

/**
 * A pricing profile of a book: the view under which prices, the main-line pointer, families, follow rules and locks are
 * kept. It is not a line. A book has at most one MAIN profile; no profile inherits from another or is assigned to a
 * player here.
 */
public record LineProfile(
        UUID profileId,
        Kind kind,
        String name,
        long version,
        boolean active,
        String actor,
        String reason,
        Instant recordedAt) {

    public enum Kind {
        MAIN,
        ALTERNATE
    }

    public LineProfile {
        if (profileId == null || kind == null || name == null || !name.matches("[A-Za-z0-9 ._-]{1,60}")) {
            throw Problem.invalid(
                    "INVALID_PROFILE", "A profile has an identifier, a kind and a name of at most 60 characters");
        }
        if (kind == Kind.MAIN && !active) {
            throw Problem.invalid("INVALID_PROFILE", "The MAIN profile of a book is not retired");
        }
    }
}
