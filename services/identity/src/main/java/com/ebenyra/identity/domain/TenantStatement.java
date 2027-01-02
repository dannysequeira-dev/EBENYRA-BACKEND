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
 * What the tenant recovery authority signs (D012-14): lines of {@code key=value}. Single keys are purpose, environment,
 * deployment, tenant, epoch, id and expires; each {@code appointee} is a verified login name and a subject identifier,
 * separated by {@code |}.
 */
public record TenantStatement(
        String purpose,
        String environment,
        String deployment,
        UUID tenantId,
        long epoch,
        UUID id,
        Instant expires,
        List<Appointee> appointees) {

    public static final String RESTORE = "RESTORE_TENANT_ADMINISTRATION";

    public record Appointee(String email, UUID subjectId) {}

    private static final Pattern LINE = Pattern.compile("([a-z]+)=([^=]+)");

    public TenantStatement {
        appointees = List.copyOf(appointees);
    }

    /** Empty for anything that is not exactly this form. */
    public static Optional<TenantStatement> parse(String text) {
        if (text == null || text.length() > 4_000) {
            return Optional.empty();
        }
        Map<String, String> single = new HashMap<>();
        List<Appointee> appointees = new ArrayList<>();
        try {
            for (String line : text.split("\n")) {
                var parts = LINE.matcher(line);
                if (!parts.matches()) {
                    return Optional.empty();
                }
                if ("appointee".equals(parts.group(1))) {
                    String[] value = parts.group(2).split("\\|", -1);
                    appointees.add(new Appointee(LoginName.of(value[0]).value(), UUID.fromString(value[1])));
                } else if (single.put(parts.group(1), parts.group(2)) != null) {
                    return Optional.empty();
                }
            }
            if (single.size() != 7 || appointees.isEmpty() || appointees.size() > 5) {
                return Optional.empty();
            }
            return Optional.of(new TenantStatement(
                    single.get("purpose"),
                    single.get("environment"),
                    single.get("deployment"),
                    UUID.fromString(single.get("tenant")),
                    Long.parseLong(single.get("epoch")),
                    UUID.fromString(single.get("id")),
                    Instant.parse(single.get("expires")),
                    appointees));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}
