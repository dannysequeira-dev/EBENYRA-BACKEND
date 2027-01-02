package com.ebenyra.tradingoperations.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.application.port.FamilyStore;
import com.ebenyra.tradingoperations.application.port.FollowStore;
import com.ebenyra.tradingoperations.application.port.LockStore;
import com.ebenyra.tradingoperations.application.port.PersonAuthority;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import com.ebenyra.tradingoperations.domain.Instruction;
import com.ebenyra.tradingoperations.domain.Lock;
import com.ebenyra.tradingoperations.domain.Work;
import java.time.Instant;
import java.util.ArrayList;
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
    private final FamilyStore families;
    private final Standing standing;

    static final String DENIED = "AUTHOR_NOT_AUTHORIZED";
    static final String UNKNOWN = "AUTHORITY_UNKNOWN";

    /** Work whose responsible person is to be asked about, and in which books. */
    record Ask(Work work, List<Scope> in) {}

    public FollowGuard(LockStore locks, FollowStore follows, FamilyStore families, Standing standing) {
        this.locks = locks;
        this.follows = follows;
        this.families = families;
        this.standing = standing;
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
        boolean unknown = false;
        for (var used : publication.families()) {
            var current = families.latest(
                            scope,
                            instruction.profileId(),
                            publication.eventId(),
                            used.templateId(),
                            used.periodCode(),
                            used.conditions())
                    .filter(config -> config.version() == used.version());
            if (current.isEmpty()) {
                return Optional.of("FAMILY_CHANGED");
            }
            // Taking the lines of a stopped family away is protective and asks no authority.
            if (!current.get().enabled()) {
                continue;
            }
            var verdict = standing.verdict(scope, Work.family(current.get()), used.author(), List.of(scope));
            if (verdict == PersonAuthority.Answer.DENIED) {
                return Optional.of(DENIED);
            }
            unknown = unknown || verdict == PersonAuthority.Answer.UNKNOWN;
        }
        return unknown ? Optional.of(UNKNOWN) : Optional.empty();
    }

    /** What is to be asked before a recalculation is judged. Inside a transaction. */
    List<Ask> asks(Scope scope, Instruction instruction) {
        var publication = instruction.publication();
        List<Ask> asks = new ArrayList<>();
        for (var used : publication.families()) {
            families.latest(
                            scope,
                            instruction.profileId(),
                            publication.eventId(),
                            used.templateId(),
                            used.periodCode(),
                            used.conditions())
                    .filter(config -> config.version() == used.version() && config.enabled())
                    .ifPresent(config -> asks.add(new Ask(Work.family(config), List.of(scope))));
        }
        return asks;
    }

    /** What is to be asked before a followed price is judged. Inside a transaction. */
    List<Ask> asks(Scope scope, FollowOrigin origin) {
        return follows.rule(scope, origin.profileId(), origin.eventId())
                .filter(rule -> rule.version() == origin.ruleVersion())
                .map(rule -> List.of(ask(scope, rule)))
                .orElse(List.of());
    }

    static Ask ask(Scope scope, FollowRule rule) {
        var source = rule.source();
        return new Ask(
                Work.rule(rule.profileId(), rule.eventId(), rule.version()),
                source.kind() == FollowRule.Kind.BOOK
                        ? List.of(scope, new Scope(scope.tenantId(), source.bookId()))
                        : List.of(scope));
    }

    /** Asks the identity owner. Never inside a transaction. */
    void ask(Scope scope, List<Ask> asks) {
        asks.forEach(one -> standing.ask(scope, one.work(), one.in()));
    }

    Optional<FollowOrigin> originOf(UUID instructionId) {
        return follows.origin(instructionId);
    }

    /** The person that a new instruction of the rule names. Inside a transaction. */
    Attribution responsible(Scope scope, FollowRule rule) {
        return standing.responsible(scope, Work.rule(rule.profileId(), rule.eventId(), rule.version()))
                .orElse(null);
    }

    Optional<String> refusal(Scope scope, FollowOrigin origin, List<UUID> marketIds, Instant now) {
        Optional<FollowRule> current = follows.rule(scope, origin.profileId(), origin.eventId())
                .filter(rule -> rule.version() == origin.ruleVersion() && rule.follows(now));
        if (current.isEmpty()) {
            return Optional.of("RULE_CHANGED");
        }
        // A rule acts with the authority of the person responsible for it, and only for as long as they have it.
        var asked = ask(scope, current.get());
        var verdict = standing.verdict(scope, asked.work(), current.get().actor(), asked.in());
        if (verdict == PersonAuthority.Answer.DENIED) {
            return Optional.of(DENIED);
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
                .map(at -> "SUPERSEDED_BY_TRADER")
                .or(() -> verdict == PersonAuthority.Answer.UNKNOWN ? Optional.of(UNKNOWN) : Optional.empty());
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

    boolean sent(UUID instructionId) {
        return follows.sent(instructionId);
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
