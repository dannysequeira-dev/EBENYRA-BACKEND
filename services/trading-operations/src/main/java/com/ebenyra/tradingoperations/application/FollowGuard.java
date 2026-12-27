package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Lock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Why a followed price may not go on offer. The authoritative question is asked in a transaction that holds the control
 * row of the profile and event, which a lock takes too.
 */
public class FollowGuard {

    private final LockStore locks;
    private final FollowStore follows;

    public FollowGuard(LockStore locks, FollowStore follows) {
        this.locks = locks;
        this.follows = follows;
    }

    Optional<String> refusal(Scope scope, FollowOrigin origin, List<UUID> marketIds, Instant now) {
        boolean current = follows.rule(scope, origin.profileId(), origin.eventId())
                .filter(rule -> rule.version() == origin.ruleVersion() && rule.follows(now))
                .isPresent();
        if (!current) {
            return Optional.of("RULE_CHANGED");
        }
        for (UUID market : marketIds) {
            Optional<Lock> lock = locks.latest(scope, origin.profileId(), market);
            if (lock.filter(held -> held.holds(now)).isPresent()) {
                return Optional.of("LOCKED");
            }
            if (lock.filter(held -> !held.freedAt().isBefore(origin.oldestObservedAt()))
                    .isPresent()) {
                return Optional.of("OBSERVED_BEFORE_UNLOCK");
            }
        }
        return follows.instructedByTrader(scope, origin.profileId(), marketIds)
                .filter(at -> !at.isBefore(origin.oldestObservedAt()))
                .map(at -> "SUPERSEDED_BY_TRADER");
    }

    List<UUID> controlled(FollowRule rule) {
        return rule.markets().stream().map(FollowRule.Controlled::marketId).toList();
    }

    void originated(Scope scope, UUID instructionId, FollowOrigin origin) {
        follows.originated(scope, instructionId, origin);
    }

    /**
     * Before the publication owner is asked for the first time. Once it may have been asked, only it can say what became
     * of the publication.
     */
    Optional<String> beforeSending(Scope scope, UUID instructionId, List<UUID> marketIds, Instant now) {
        if (follows.sent(instructionId)) {
            return Optional.empty();
        }
        Optional<String> refusal = follows.origin(instructionId)
                .map(origin -> refusal(scope, origin, marketIds, now))
                .orElseThrow(() -> new IllegalStateException("A followed instruction has no origin"));
        if (refusal.isEmpty()) {
            follows.markSent(instructionId);
        }
        return refusal;
    }
}
