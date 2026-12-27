package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.StreamService;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * A position in the log of one book, as callers hold it. It grants nothing: whoever reads with it needs the book's
 * scope, and is told only of what that book shows or showed.
 */
final class StreamCursor {

    private StreamCursor() {}

    static String write(Scope scope, StreamService.Position position) {
        if (position == null) {
            return null;
        }
        String body = scope.bookId() + "|" + position.epoch() + "|" + position.sequence();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(body.getBytes(StandardCharsets.UTF_8));
    }

    static StreamService.Position read(Scope scope, String cursor) {
        try {
            if (cursor.length() <= 256) {
                String[] parts =
                        new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
                if (parts.length == 3 && scope.bookId().toString().equals(parts[0])) {
                    return new StreamService.Position(UUID.fromString(parts[1]), Long.parseLong(parts[2]));
                }
            }
        } catch (IllegalArgumentException damaged) {
            // Answered as below.
        }
        throw Problem.invalid("INVALID_CURSOR", "The cursor does not belong to this book's stream");
    }
}
