package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.Attribution;
import com.ebenyra.tradingoperations.domain.FollowOrigin;
import com.ebenyra.tradingoperations.domain.FollowRule;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface FollowStore {

    /** Orders rule changes of a tenant until the transaction ends, so that no two of them make a cycle. */
    void orderRuleChanges(UUID tenantId);

    Optional<FollowRule> rule(Scope scope, UUID profileId, UUID eventId);

    void add(Scope scope, FollowRule rule, Attribution by);

    /** The rules of the book that follow now. */
    List<FollowRule> standing(Scope scope, Instant now);

    /** Whether the profile follows a book on the event. */
    boolean followsBook(Scope scope, UUID profileId, UUID eventId, Instant now);

    /** Whether a rule of the tenant follows the profile of this book on the event. */
    boolean followed(Scope scope, UUID profileId, UUID eventId, Instant now);

    int count(Scope scope, Instant now);

    record Following(Scope scope, FollowRule rule) {}

    /** Rules that follow, of every scope, in a stable order. */
    List<Following> following(Instant now, int offset, int limit);

    void originated(Scope scope, UUID instructionId, FollowOrigin origin);

    Optional<FollowOrigin> origin(UUID instructionId);

    /** @param last when the newest of them was decided; {@link Instant#MIN} when there is none */
    record Blocked(int inARow, Instant last) {}

    /** The newest following instructions of the profile and event that ended because the book is blocked. */
    Blocked blocked(Scope scope, UUID profileId, UUID eventId);

    /**
     * The inputs of the newest instruction that followed for the profile and event and did not end because the book is
     * blocked.
     */
    Map<UUID, FollowOrigin.Input> used(Scope scope, UUID profileId, UUID eventId);

    /** When a trader, not a rule, last instructed one of the markets in the profile. */
    Optional<Instant> instructedByTrader(Scope scope, UUID profileId, List<UUID> marketIds);

    /** Whether the publication owner may have been asked already. */
    boolean sent(UUID instructionId);

    void markSent(UUID instructionId);

    record Skip(long ruleVersion, String code, Instant recordedAt) {}

    /** Whether this skip is a new one: the same inputs skipped again are recorded once. */
    boolean skipped(Scope scope, FollowRule rule, String inputs, String code);

    List<Skip> skips(Scope scope, UUID profileId, UUID eventId, int limit);
}
