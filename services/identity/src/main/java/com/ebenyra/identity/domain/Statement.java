package com.ebenyra.identity.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The text that both authority keys sign (ADR-032): lines of {@code key=value}. Single keys are purpose, environment,
 * deployment, epoch, id and expires; {@code email} names an invited person and {@code lock} a subject to lock, each as
 * often as needed.
 */
public record Statement(
        String purpose,
        String environment,
        String deployment,
        long epoch,
        UUID id,
        Instant expires,
        List<String> emails,
        List<UUID> locks) {

    private static final Pattern LINE = Pattern.compile("([a-z]+)=([^=]+)");

    public Statement {
        emails = List.copyOf(emails);
        locks = List.copyOf(locks);
    }

    /** Empty for anything that is not exactly this form: an unknown, repeated or missing line. */
    public static Optional<Statement> parse(String text) {
        if (text == null || text.length() > 4_000) {
            return Optional.empty();
        }
        Map<String, String> single = new HashMap<>();
        List<String> emails = new ArrayList<>();
        List<UUID> locks = new ArrayList<>();
        try {
            for (String line : text.split("\n")) {
                var parts = LINE.matcher(line);
                if (!parts.matches()) {
                    return Optional.empty();
                }
                String value = parts.group(2);
                switch (parts.group(1)) {
                    case "email" -> emails.add(LoginName.of(value).value());
                    case "lock" -> locks.add(UUID.fromString(value));
                    case "purpose", "environment", "deployment", "epoch", "id", "expires" -> {
                        if (single.put(parts.group(1), value) != null) {
                            return Optional.empty();
                        }
                    }
                    default -> {
                        return Optional.empty();
                    }
                }
            }
            if (single.size() != 6) {
                return Optional.empty();
            }
            return Optional.of(new Statement(
                    single.get("purpose"),
                    single.get("environment"),
                    single.get("deployment"),
                    Long.parseLong(single.get("epoch")),
                    UUID.fromString(single.get("id")),
                    Instant.parse(single.get("expires")),
                    emails,
                    locks));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
