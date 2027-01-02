package com.ebenyra.playeraccount.domain;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Something that an account may not do. A suspension is a restriction of its own kind. The operations are names such as
 * {@code WAGER}; {@code ALL} covers every one.
 *
 * @param liftedAt null while it holds
 */
public record Restriction(
        UUID id,
        UUID tenantId,
        UUID bookId,
        UUID accountId,
        Kind kind,
        Level level,
        Set<String> operations,
        String reasonCode,
        String placedBy,
        Instant placedAt,
        UUID caseId,
        Instant liftedAt) {

    public static final String ALL = "ALL";

    public enum Kind {
        RESTRICTION,
        SUSPENSION
    }

    /** The class of a restriction. Only {@code COMMERCIAL} is ever lifted in this spec (F012-03). */
    public enum Level {
        COMMERCIAL,
        COMPLIANCE,
        PROTECTIVE
    }

    public Restriction {
        operations = Set.copyOf(operations);
    }

    public boolean open() {
        return liftedAt == null;
    }

    public boolean covers(String operation) {
        return operations.contains(ALL) || operations.contains(operation);
    }
}
