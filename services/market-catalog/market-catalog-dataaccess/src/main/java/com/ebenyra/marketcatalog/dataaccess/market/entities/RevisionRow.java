package com.ebenyra.marketcatalog.dataaccess.market.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity(name = "MarketDefinitionRevisionRow")
@Table(name = "market_definition_revision")
@DynamicUpdate
public class RevisionRow {

    @Embeddable
    public record Key(
            @Column(name = "entry_id") UUID entryId,
            @Column(name = "revision") int revision) implements Serializable {}

    @EmbeddedId
    private Key key;

    @Column(nullable = false)
    private String state;

    @Column(nullable = false, updatable = false)
    private String name;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String document;

    @Column(name = "document_format", nullable = false, updatable = false)
    private int documentFormat;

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

    protected RevisionRow() {}

    public RevisionRow(Key key, String name, String document, String actor, String reason, Instant at) {
        this.key = key;
        this.state = "DRAFT";
        this.name = name;
        this.document = document;
        this.documentFormat = 1;
        this.actor = actor;
        this.reason = reason;
        this.createdAt = at;
    }

    public void activate(String by, String because, Instant at) {
        state = "ACTIVE";
        activatedBy = by;
        activationReason = because;
        activatedAt = at;
    }

    public int revision() {
        return key.revision();
    }

    public boolean active() {
        return "ACTIVE".equals(state);
    }

    public String name() {
        return name;
    }

    public String document() {
        return document;
    }
}
