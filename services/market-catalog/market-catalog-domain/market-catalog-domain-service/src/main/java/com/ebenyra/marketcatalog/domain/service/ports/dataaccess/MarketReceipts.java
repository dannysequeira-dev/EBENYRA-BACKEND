package com.ebenyra.marketcatalog.domain.service.ports.dataaccess;

import com.ebenyra.marketcatalog.domain.core.entities.Definition;
import com.ebenyra.marketcatalog.domain.core.entities.DefinitionRevision;
import com.ebenyra.marketcatalog.domain.core.entities.Market;
import java.util.Optional;
import java.util.UUID;

/** Makes a repeated command answer as the first one did, within the transaction of its effect. */
public interface MarketReceipts {

    /** The answer of a command: a definition with a revision, or a market. */
    record Outcome(Definition definition, DefinitionRevision revision, Market market) {}

    /** The answer of an applied command with this key; a key used for another command is refused. */
    Optional<Outcome> find(UUID tenantId, String key, String requestHash);

    /** As {@link #find}, and otherwise claims the key for this command. */
    Optional<Outcome> claim(UUID tenantId, String key, String requestHash);

    void complete(UUID tenantId, String key, Outcome outcome);
}
