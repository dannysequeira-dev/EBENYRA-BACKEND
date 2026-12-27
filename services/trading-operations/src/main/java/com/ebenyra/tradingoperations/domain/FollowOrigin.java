package com.ebenyra.tradingoperations.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Which version of a rule made an instruction, and from which inputs. */
public record FollowOrigin(
        UUID profileId,
        UUID eventId,
        long ruleVersion,
        Instant oldestObservedAt,
        Instant expiresAt,
        Map<UUID, Input> inputs) {

    public record Input(String reference, Instant observedAt) {}

    public FollowOrigin {
        inputs = Map.copyOf(inputs);
    }

    /** True when something is new and nothing is older than what was used before. */
    public boolean advances(Map<UUID, Input> used) {
        boolean news = false;
        for (var entry : inputs.entrySet()) {
            Input before = used.get(entry.getKey());
            if (before != null && entry.getValue().observedAt().isBefore(before.observedAt())) {
                return false;
            }
            news |= before == null
                    || !before.reference().equals(entry.getValue().reference());
        }
        return news;
    }
}
