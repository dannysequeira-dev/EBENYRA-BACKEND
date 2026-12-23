package com.ebenyra.eventlifecycle.domain.service.ports.dataaccess;

import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Makes a repeated command answer as the first one did, within the transaction of its effect. */
public interface EventReceipts {

    /** The answer of a command: the fixtures as it left them and the link that it made, if any. */
    record Outcome(List<Fixture> fixtures, Relationship relationship) {
        public Outcome {
            fixtures = List.copyOf(fixtures);
        }
    }

    /** The answer of an applied command with this key; a key used for another command is refused. */
    Optional<Outcome> find(UUID tenantId, String key, String requestHash);

    /** As {@link #find}, and otherwise claims the key for this command. */
    Optional<Outcome> claim(UUID tenantId, String key, String requestHash);

    void complete(UUID tenantId, String key, Outcome outcome);
}
