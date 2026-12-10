package com.ebenyra.recoverycontrol.domain;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/** The one way a time is written in a signed statement: RFC 3339 in UTC, to the second. */
final class StatementTimes {

    private static final Pattern TIME = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z");

    private StatementTimes() {}

    static Optional<Instant> parse(String text) {
        if (!TIME.matcher(text).matches()) {
            return Optional.empty();
        }
        try {
            // Such as 24:00:00, which is read as another day.
            return Optional.of(Instant.parse(text))
                    .filter(time -> time.toString().equals(text));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }
}
