package com.ebenyra.marketcatalog.dataaccess.market.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

@Entity(name = "MarketDefinitionRow")
@Table(name = "market_definition")
@DynamicUpdate
public class DefinitionRow {

    /** The stored values, as the mapper reads and writes them. */
    public record Values(
            UUID id,
            UUID tenantId,
            String kind,
            String code,
            int latestRevision,
            int activeRevision,
            long version,
            boolean archived) {}

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(nullable = false, updatable = false)
    private String kind;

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

    protected DefinitionRow() {}

    public DefinitionRow(Values values) {
        id = values.id();
        tenantId = values.tenantId();
        kind = values.kind();
        code = values.code();
        update(values);
    }

    public final void update(Values values) {
        latestRevision = values.latestRevision();
        activeRevision = values.activeRevision();
        version = values.version();
    }

    public void archive(String actor, String reason, Instant at) {
        archivedAt = at;
        archivedBy = actor;
        archiveReason = reason;
    }

    public Values values() {
        return new Values(id, tenantId, kind, code, latestRevision, activeRevision, version, archivedAt != null);
    }
}
