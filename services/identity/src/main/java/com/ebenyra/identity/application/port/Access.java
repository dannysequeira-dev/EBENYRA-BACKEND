package com.ebenyra.identity.application.port;

import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.Restriction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The catalog, the authority of staff, the tenant-scoped references and the record of decisions. */
public interface Access {

    /** The permissions of these names that the catalog knows. */
    Map<String, Permission> catalog(List<String> names);

    /** Not revoked and not of a withdrawn role version. Expiry is judged by the caller. */
    List<Grant> grants(UUID subjectId);

    List<Restriction> restrictions(UUID subjectId);

    /** The version of the authority of a tenant, or of the platform for null; 0 for a tenant without any. */
    long version(UUID tenantId);

    /** Random, stable and never reissued; made on first use. */
    UUID actorRef(UUID tenantId, UUID subjectId);

    UUID sessionRef(UUID tenantId, UUID sessionId);

    Optional<UUID> subjectOfActor(UUID tenantId, UUID actorRef);

    Optional<UUID> sessionOfRef(UUID tenantId, UUID sessionRef);

    /** @param kind EVALUATION or STANDING; outcome PERMITTED, REFUSED or UNKNOWN */
    record Decision(
            UUID id,
            Instant at,
            String kind,
            String presenter,
            String target,
            UUID subjectId,
            UUID sessionId,
            String scopeKind,
            UUID tenantId,
            UUID bookId,
            String accessClass,
            String permissions,
            String outcome,
            String reason,
            Long grantVersion,
            Long epoch,
            UUID contextId,
            String operation,
            String operationKey,
            String requestHash,
            String correlation) {}

    void record(Decision decision);
}
