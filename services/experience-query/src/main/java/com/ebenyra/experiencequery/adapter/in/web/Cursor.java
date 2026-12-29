package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.experiencequery.application.QueryService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Where a list goes on. It holds for one query. It is checked against damage and mix-ups and grants nothing: a caller
 * who forges one only moves within the events that the query already shows.
 */
final class Cursor {

    private Cursor() {}

    static String write(String query, QueryService.After after) {
        if (after == null) {
            return null;
        }
        String start =
                after.scheduledStart() == null ? "" : after.scheduledStart().toString();
        String body = after.generation() + "|" + start + "|" + after.eventId();
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((body + "|" + digest(query + "|" + body)).getBytes(StandardCharsets.UTF_8));
    }

    static QueryService.After read(String cursor, String query) {
        if (cursor == null) {
            return null;
        }
        try {
            if (cursor.length() > 512) {
                throw invalid();
            }
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 4
                    || !digest(query + "|" + parts[0] + "|" + parts[1] + "|" + parts[2])
                            .equals(parts[3])) {
                throw invalid();
            }
            Instant start = parts[1].isEmpty() ? null : Instant.parse(parts[1]);
            if (start != null && !storable(start)) {
                throw invalid();
            }
            return new QueryService.After(Long.parseLong(parts[0]), start, UUID.fromString(parts[2]));
        } catch (IllegalArgumentException | DateTimeParseException damaged) {
            throw invalid();
        }
    }

    /** A time that the database can compare with: anything else is a caller's mistake, not a failure. */
    static boolean storable(Instant time) {
        // The bounds that the event owner accepts, so that every start it states can be paged past.
        return !time.isBefore(Instant.parse("1900-01-01T00:00:00Z"))
                && !time.isAfter(Instant.parse("2200-01-01T00:00:00Z"));
    }

    private static Problem invalid() {
        return Problem.invalid("INVALID_CURSOR", "The cursor does not belong to this list");
    }

    private static String digest(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException absent) {
            throw new IllegalStateException(absent);
        }
    }
}
