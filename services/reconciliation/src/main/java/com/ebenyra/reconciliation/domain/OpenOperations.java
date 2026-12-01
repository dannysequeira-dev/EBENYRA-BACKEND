package com.ebenyra.reconciliation.domain;

import java.util.Set;
import java.util.UUID;

/**
 * The unfinished operations of a wallet. Only the work that still advances explains a missing effect
 * for now: a blocked operation waits for a person and explains nothing.
 */
public record OpenOperations(Set<UUID> advancing, Set<UUID> blocked) {

    public OpenOperations {
        advancing = Set.copyOf(advancing);
        blocked = Set.copyOf(blocked);
    }
}
