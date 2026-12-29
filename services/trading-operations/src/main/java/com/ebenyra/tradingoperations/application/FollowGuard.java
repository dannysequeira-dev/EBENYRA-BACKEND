package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.Lock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * Why a followed price may not go on offer. The authoritative question is asked in a transaction that holds the control
 * row of the profile and event, which a lock takes too.
 */
public class FollowGuard {

    private final LockStore locks;
    private final FollowStore follows;
    private final FamilyStore families;
    private final BiPredicate<String, List<Scope>> authorized;

    public FollowGuard(
            LockStore locks, FollowStore follows, FamilyStore families, BiPredicate<String, List<Scope>> authorized) {
        this.locks = locks;
        this.follows = follows;
        this.families = families;
        this.authorized = authorized;
    }

    /** Whether a lock holds any of the markets now. */
    boolean locked(Scope scope, UUID profileId, List<UUID> marketIds, Instant now) {
        return marketIds.stream()
                .anyMatch(market -> locks.latest(scope, profileId, market)
                        .filter(held -> held.holds(now))
                        .isPresent());
    }

    /**
     * Why a recalculation may not go further now: a lock, or a family whose configuration is no longer the one it was
     * made with or whose author may no longer publish.
     */
    Optional<String> blocked(Scope scope, Instruction instruction, List<UUID> marketIds, Instant now) {
        if (locked(scope, instruction.profileId(), marketIds, now)) {
            return Optional.of("LOCKED");
        }
        var publication = instruction.publication();
        for (var used : publication.families()) {
            boolean current = families.latest(
                            scope,
                            instruction.profileId(),
                            publication.eventId(),
                            used.templateId(),
                            used.periodCode(),
                            used.conditions())
                    .filter(config -> config.version() == used.version())
                    .isPresent();
            if (!current) {
                return Optional.of("FAMILY_CHANGED");
            }
            if (!authorized.test(used.author(), List.of(scope))) {
                return Optional.of("AUTHOR_NOT_AUTHORIZED");
            }
        }
        return Optional.empty();
    }

    Optional<String> refusal(Scope scope, FollowOrigin origin, List<UUID> marketIds, Instant now) {
        Optional<FollowRule> current = follows.rule(scope, origin.profileId(), origin.eventId())
                .filter(rule -> rule.version() == origin.ruleVersion() && rule.follows(now));
        if (current.isEmpty()) {
            return Optional.of("RULE_CHANGED");
        }
        // A rule acts with its author's authority only for as long as the author has it.
        var source = current.get().source();
        List<Scope> scopes = source.kind() == FollowRule.Kind.BOOK
                ? List.of(scope, new Scope(scope.tenantId(), source.bookId()))
                : List.of(scope);
        if (!authorized.test(current.get().actor(), scopes)) {
            return Optional.of("AUTHOR_NOT_AUTHORIZED");
        }
        if (origin.expiresAt() != null && !origin.expiresAt().isAfter(now)) {
            return Optional.of("PROPOSAL_EXPIRED");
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

    /** Why the instruction, priced or not, may not go further now. */
    Optional<String> overtaken(Scope scope, UUID instructionId, List<UUID> marketIds, Instant now) {
        return follows.origin(instructionId)
                .map(origin -> refusal(scope, origin, marketIds, now))
                .orElseThrow(() -> new IllegalStateException("A followed instruction has no origin"));
    }

    /**
     * @param again whether the publication owner may have been asked already, so that only it can say what became of
     *     the publication
     * @param refusal why it may not go on offer
     */
    record Sending(boolean again, Optional<String> refusal) {}

    /** Before the publication owner is asked, every time; the first permitted time is remembered. */
    Sending beforeSending(Scope scope, UUID instructionId, List<UUID> marketIds, Instant now) {
        boolean again = follows.sent(instructionId);
        Optional<String> refusal = overtaken(scope, instructionId, marketIds, now);
        if (!again && refusal.isEmpty()) {
            follows.markSent(instructionId);
        }
        return new Sending(again, refusal);
    }
}
