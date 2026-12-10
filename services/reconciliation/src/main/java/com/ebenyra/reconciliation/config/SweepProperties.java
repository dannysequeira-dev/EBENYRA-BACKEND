package com.ebenyra.reconciliation.config;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The schedule of routine reconciliation. It is off by default. Every value bounds work or time; none of them is an
 * approved threshold (ADR-010).
 *
 * @param enabled whether this instance runs the schedule; there is no inventory of scopes, so it also needs {@code scopes}
 * @param principal the name that the runs of the schedule are requested by
 * @param scopes the scopes that every sweep runs; at most 200
 * @param initialDelay wait after startup before the first tick
 * @param interval pause between the end of a tick and the next
 * @param scopeTimeout the longest that one attempt of one scope may take
 * @param attempts attempts of a scope before it is an error or a timeout
 * @param backoff pause before the next attempt, multiplied by the attempt that failed
 * @param lease how long a sweep belongs to an instance without a renewal
 * @param shutdownGrace how long a stopping instance waits for the scope it is on
 */
@ConfigurationProperties("ebenyra.reconciliation.schedule")
public record SweepProperties(
        boolean enabled,
        String principal,
        List<Entry> scopes,
        Duration initialDelay,
        Duration interval,
        Duration scopeTimeout,
        Integer attempts,
        Duration backoff,
        Duration lease,
        Duration shutdownGrace) {

    /** One scope of the schedule. */
    public record Entry(UUID tenantId, UUID bookId) {}

    public SweepProperties {
        principal = principal == null || principal.isBlank() ? "routine-reconciliation-schedule" : principal;
        scopes = scopes == null ? List.of() : List.copyOf(scopes);
        initialDelay = initialDelay == null ? Duration.ofMinutes(1) : initialDelay;
        interval = interval == null ? Duration.ofMinutes(15) : interval;
        scopeTimeout = scopeTimeout == null ? Duration.ofMinutes(5) : scopeTimeout;
        attempts = attempts == null ? Integer.valueOf(3) : attempts;
        backoff = backoff == null ? Duration.ofSeconds(5) : backoff;
        lease = lease == null ? Duration.ofMinutes(25) : lease;
        shutdownGrace = shutdownGrace == null ? Duration.ofSeconds(15) : shutdownGrace;
        if (scopes.size() > 200) {
            throw new IllegalStateException("A schedule runs at most 200 scopes");
        }
        if (enabled && scopes.isEmpty()) {
            throw new IllegalStateException(
                    "A schedule that is on needs the scopes to run: nothing discovers them, and nothing is assumed");
        }
        if (scopes.stream().anyMatch(entry -> entry.tenantId() == null || entry.bookId() == null)) {
            throw new IllegalStateException("Every scope of the schedule names a tenant and a book");
        }
        if (initialDelay.isNegative() || interval.compareTo(Duration.ofSeconds(1)) < 0) {
            throw new IllegalStateException("The interval of the schedule is at least one second");
        }
        if (shutdownGrace.isNegative() || shutdownGrace.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException("The shutdown grace is at most five minutes");
        }
    }
}
