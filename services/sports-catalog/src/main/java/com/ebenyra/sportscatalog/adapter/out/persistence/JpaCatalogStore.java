package com.ebenyra.sportscatalog.adapter.out.persistence;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.sportscatalog.application.port.CatalogStore;
import com.ebenyra.sportscatalog.domain.CatalogEntry;
import com.ebenyra.sportscatalog.domain.CatalogKind;
import com.ebenyra.sportscatalog.domain.CatalogRevision;
import com.ebenyra.sportscatalog.domain.CatalogState;
import com.ebenyra.sportscatalog.domain.Definition;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.LockModeType;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.type.SqlTypes;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** The catalog in the database of this service. Its rows are not the domain types and never leave this class. */
@Repository
public class JpaCatalogStore implements CatalogStore {

    private final EntityManager entities;
    private final JsonMapper json;

    public JpaCatalogStore(EntityManagerFactory factory, JsonMapper json) {
        this.entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        this.json = json;
    }

    @Override
    public void create(CatalogEntry entry, CatalogRevision first, String actor, String reason) {
        entities.persist(new EntryRow(entry));
        try {
            entities.flush();
        } catch (ConstraintViolationException refused) {
            if ("catalog_entry_code".equals(refused.getConstraintName())) {
                throw Problem.conflict("CODE_ALREADY_EXISTS", "The code is already used under this parent");
            }
            throw refused;
        }
        entities.persist(row(entry.id(), first, actor, reason));
    }

    @Override
    public Optional<CatalogEntry> lock(UUID tenantId, UUID id) {
        return locked(tenantId, id, LockModeType.PESSIMISTIC_WRITE);
    }

    @Override
    public Optional<CatalogEntry> lockShared(UUID tenantId, UUID id) {
        return locked(tenantId, id, LockModeType.PESSIMISTIC_READ);
    }

    private Optional<CatalogEntry> locked(UUID tenantId, UUID id, LockModeType mode) {
        return entities.createQuery("from CatalogEntryRow e where e.tenantId = :tenant and e.id = :id", EntryRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("id", id)
                .setLockMode(mode)
                .getResultStream()
                .findFirst()
                .map(EntryRow::entry);
    }

    @Override
    public Optional<CatalogEntry> find(UUID tenantId, UUID id) {
        return Optional.ofNullable(entities.find(EntryRow.class, id))
                .filter(found -> found.tenantId.equals(tenantId))
                .map(EntryRow::entry);
    }

    @Override
    public Optional<CatalogRevision> revision(UUID id, int revision) {
        RevisionRow found = entities.find(RevisionRow.class, new RevisionKey(id, revision));
        if (found == null) {
            return Optional.empty();
        }
        CatalogKind kind = entities.find(EntryRow.class, id).kind;
        return Optional.of(new CatalogRevision(revision, found.state, found.name, read(kind, found.definition)));
    }

    @Override
    public void saveRevision(CatalogEntry entry, CatalogRevision next, String actor, String reason) {
        entities.find(EntryRow.class, entry.id()).apply(entry);
        entities.persist(row(entry.id(), next, actor, reason));
    }

    @Override
    public void activate(CatalogEntry entry, int revision, String actor, String reason) {
        entities.find(EntryRow.class, entry.id()).apply(entry);
        RevisionRow row = entities.find(RevisionRow.class, new RevisionKey(entry.id(), revision));
        row.state = CatalogState.ACTIVE;
        row.activatedBy = actor;
        row.activationReason = reason;
        row.activatedAt = Instant.now();
        entities.flush();
    }

    @Override
    public void archive(CatalogEntry entry, String actor, String reason) {
        EntryRow row = entities.find(EntryRow.class, entry.id());
        row.apply(entry);
        row.archivedAt = Instant.now();
        row.archivedBy = actor;
        row.archiveReason = reason;
        entities.flush();
    }

    @Override
    public List<CatalogEntry> list(UUID tenantId, CatalogKind kind, UUID parentId, UUID after, int limit) {
        EntryRow last = after == null ? null : entities.find(EntryRow.class, after);
        if (after != null && (last == null || !last.tenantId.equals(tenantId))) {
            return List.of();
        }
        StringBuilder where = new StringBuilder("from CatalogEntryRow e where e.tenantId = :tenant and e.kind = :kind");
        if (parentId != null) {
            where.append(" and e.parentId = :parent");
        }
        if (last != null) {
            where.append(" and (e.code > :code or (e.code = :code and e.id > :after))");
        }
        var query = entities.createQuery(where.append(" order by e.code, e.id").toString(), EntryRow.class)
                .setParameter("tenant", tenantId)
                .setParameter("kind", kind)
                .setMaxResults(limit);
        if (parentId != null) {
            query.setParameter("parent", parentId);
        }
        if (last != null) {
            query.setParameter("code", last.code).setParameter("after", last.id);
        }
        return query.getResultStream().map(EntryRow::entry).toList();
    }

    private RevisionRow row(UUID entryId, CatalogRevision revision, String actor, String reason) {
        RevisionRow row = new RevisionRow();
        row.key = new RevisionKey(entryId, revision.revision());
        row.state = revision.state();
        row.name = revision.name();
        row.definition = json.writeValueAsString(revision.definition());
        row.actor = actor;
        row.reason = reason;
        row.createdAt = Instant.now();
        return row;
    }

    private Definition read(CatalogKind kind, String document) {
        Class<? extends Definition> shape = switch (kind) {
            case SPORT -> Definition.Sport.class;
            case COMPETITION -> Definition.Competition.class;
            case SEASON -> Definition.Season.class;
            case PARTICIPANT -> Definition.Participant.class;
        };
        return json.readValue(document, shape);
    }

    @Entity(name = "CatalogEntryRow")
    @Table(name = "catalog_entry")
    @DynamicUpdate
    static class EntryRow {

        @Id
        private UUID id;

        @Column(name = "tenant_id", nullable = false, updatable = false)
        private UUID tenantId;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false, updatable = false)
        private CatalogKind kind;

        @Column(name = "parent_id", updatable = false)
        private UUID parentId;

        @Column(nullable = false, updatable = false)
        private String code;

        @Column(name = "latest_revision", nullable = false)
        private int latestRevision;

        @Column(name = "active_revision", nullable = false)
        private int activeRevision;

        @Column(nullable = false)
        private long version;

        @Column(name = "archived_at")
        private Instant archivedAt;

        @Column(name = "archived_by")
        private String archivedBy;

        @Column(name = "archive_reason")
        private String archiveReason;

        protected EntryRow() {}

        EntryRow(CatalogEntry entry) {
            id = entry.id();
            tenantId = entry.tenantId();
            kind = entry.kind();
            parentId = entry.parentId();
            code = entry.code();
            apply(entry);
        }

        final void apply(CatalogEntry entry) {
            latestRevision = entry.latestRevision();
            activeRevision = entry.activeRevision();
            version = entry.version();
        }

        CatalogEntry entry() {
            return new CatalogEntry(
                    id, tenantId, kind, parentId, code, latestRevision, activeRevision, version, archivedAt != null);
        }
    }

    @Embeddable
    record RevisionKey(
            @Column(name = "entry_id") UUID entryId,
            @Column(name = "revision") int revision) implements Serializable {}

    @Entity(name = "CatalogRevisionRow")
    @Table(name = "catalog_revision")
    @DynamicUpdate
    static class RevisionRow {

        @EmbeddedId
        private RevisionKey key;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false)
        private CatalogState state;

        @Column(nullable = false, updatable = false)
        private String name;

        @JdbcTypeCode(SqlTypes.JSON)
        @Column(nullable = false, updatable = false)
        private String definition;

        @Column(name = "created_by", nullable = false, updatable = false)
        private String actor;

        @Column(nullable = false, updatable = false)
        private String reason;

        @Column(name = "created_at", nullable = false, updatable = false)
        private Instant createdAt;

        @Column(name = "activated_by")
        private String activatedBy;

        @Column(name = "activation_reason")
        private String activationReason;

        @Column(name = "activated_at")
        private Instant activatedAt;

        /** The shape of the stored document, so that a later shape can still read an older one. */
        @Column(name = "definition_format", nullable = false, updatable = false)
        private int definitionFormat = 1;

        protected RevisionRow() {}
    }
}
