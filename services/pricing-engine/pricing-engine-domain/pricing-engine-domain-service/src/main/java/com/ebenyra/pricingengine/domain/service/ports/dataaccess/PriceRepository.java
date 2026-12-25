package com.ebenyra.pricingengine.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The price history of one scope. */
public interface PriceRepository {

    /** The one outcome of a command key: a generation or a refusal, with the hash of what it asked. */
    record Recorded(String requestHash, Generation generation, Refusal refusal) {}

    record Refusal(String kind, String code) {}

    /** Ends the key with a refusal. False when it has an outcome already; waits for a concurrent writer of the key. */
    boolean refuseKey(Scope scope, String commandKey, String requestHash, String actor, String reason, Refusal refusal);

    Optional<Recorded> recorded(Scope scope, String commandKey);

    /** Every price of one calculation, or empty when the scope has no such generation. */
    Optional<Generation> generation(Scope scope, UUID generationId);

    /** False when the key is recorded already; a concurrent command with the same key waits for this answer. */
    boolean record(Scope scope, String commandKey, String requestHash, UUID generationId, String actor, String reason);

    Optional<PriceBatch> current(Scope scope, UUID profileId, UUID marketId);

    /** Appends the version and moves the pointer from the expected one; false when the pointer moved meanwhile. */
    boolean append(Scope scope, PriceBatch batch, long expectedVersion);

    Optional<PriceBatch> version(Scope scope, UUID profileId, UUID marketId, long version);

    List<PriceBatch> history(Scope scope, UUID profileId, UUID marketId, long after, int limit);

    /** False when this refusal of this command is kept already, so that repeating a command adds nothing. */
    boolean refused(Scope scope, UUID refusalId, String commandKey, UUID marketId, String actor, String code);
}
