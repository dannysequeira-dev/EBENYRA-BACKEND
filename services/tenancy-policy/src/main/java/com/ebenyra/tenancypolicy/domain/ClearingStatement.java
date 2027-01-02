package com.ebenyra.tenancypolicy.domain;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The text that both authority keys sign to clear a false alarm: one line of {@code key=value} each, bound to the peer
 * and to what was witnessed of it.
 */
public record ClearingStatement(
        String purpose,
        String environment,
        String deployment,
        String peer,
        long epoch,
        long number,
        String digest,
        UUID id,
        Instant expires) {

    public static final String PURPOSE = "CLEAR_ROLLBACK_ALARM";

    private static final Set<String> NAMES =
            Set.of("purpose", "environment", "deployment", "peer", "epoch", "number", "digest", "id", "expires");

    /** Empty for anything that is not exactly this form: an unknown, repeated or missing line. */
    public static Optional<ClearingStatement> parse(String text) {
        if (text == null || text.length() > 1_000) {
            return Optional.empty();
        }
        Map<String, String> lines = new HashMap<>();
        for (String line : text.split("\n")) {
            String[] parts = line.split("=", 2);
            if (parts.length != 2 || !NAMES.contains(parts[0]) || lines.put(parts[0], parts[1]) != null) {
                return Optional.empty();
            }
        }
        if (lines.size() != NAMES.size()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ClearingStatement(
                    lines.get("purpose"),
                    lines.get("environment"),
                    lines.get("deployment"),
                    lines.get("peer"),
                    Long.parseLong(lines.get("epoch")),
                    Long.parseLong(lines.get("number")),
                    lines.get("digest"),
                    UUID.fromString(lines.get("id")),
                    Instant.parse(lines.get("expires"))));
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            return Optional.empty();
        }
    }
}
