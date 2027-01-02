package com.ebenyra.playeraccount.application.port;

import com.ebenyra.playeraccount.domain.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Command receipts, facts and audit records, all in the transaction of the change. */
public interface Journal {

    record Stored(boolean pending, Map<String, String> body) {
        public Stored {
            body = Map.copyOf(body);
        }
    }

    /** @param bookId null for a fact of the tenant, such as a protective case */
    record Fact(
            String type,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            UUID bookId,
            Map<String, String> payload) {
        public Fact {
            payload = Map.copyOf(payload);
        }
    }

    record Published(
            long position,
            UUID eventId,
            String type,
            UUID aggregateId,
            long aggregateVersion,
            UUID tenantId,
            UUID bookId,
            String payload,
            long epoch) {}

    Optional<Stored> claim(String scope, UUID tenantId, String key, String requestHash);

    void complete(String scope, String key, Stored answer);

    /** The head is held until the commit, so that positions become visible in commit order. */
    void fact(Fact fact, String actor);

    void audit(UUID tenantId, Principal actor, String operation, String reason, String outcome);

    long factHead();

    List<Published> factsAfter(long position, int limit);
}
