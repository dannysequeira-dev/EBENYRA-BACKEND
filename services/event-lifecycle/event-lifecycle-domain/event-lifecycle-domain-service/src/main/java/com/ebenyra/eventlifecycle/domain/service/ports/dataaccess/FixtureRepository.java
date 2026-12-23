package com.ebenyra.eventlifecycle.domain.service.ports.dataaccess;

import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Change;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.RelationType;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The fixtures of one tenant at a time, with their append-only revisions and links. */
public interface FixtureRepository {

    /** The filters of a list. A null filter does not restrict. */
    record Criteria(
            EventStatus status,
            UUID sportId,
            UUID competitionId,
            UUID seasonId,
            Instant startFrom,
            Instant startTo,
            Instant afterStart,
            UUID afterId,
            int limit) {}

    /** A stored revision of a fixture and the change that made it. */
    record Revision(Fixture fixture, Change change) {}

    /** Refuses a second fixture with the same key in the tenant. */
    void create(Fixture fixture, Change change);

    /** Stores the next revision; the caller holds the lock of the fixture. */
    void save(Fixture fixture, Change change);

    Optional<Fixture> lock(UUID tenantId, UUID id);

    Optional<Fixture> find(UUID tenantId, UUID id);

    Optional<Fixture> findRevision(UUID tenantId, UUID id, int revision);

    /** Revisions above the given one, oldest first. */
    List<Revision> history(UUID tenantId, UUID id, int after, int limit);

    /** Ordered by scheduled start, then identity. */
    List<Fixture> search(UUID tenantId, Criteria criteria);

    /** Until the transaction ends, no other transaction of the tenant adds a link. */
    void lockRelationships(UUID tenantId);

    /** Whether a chain of parent links leads from the ancestor down to the descendant. */
    boolean isAncestor(UUID tenantId, UUID ancestorId, UUID descendantId);

    /** Refuses a link that already exists. */
    void link(UUID tenantId, Relationship relationship, String actor, String reason, Instant at);

    boolean linked(UUID tenantId, RelationType type, UUID sourceId, UUID targetId);
}
