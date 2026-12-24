package com.ebenyra.marketcatalog.dataaccess.market.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** Append only. */
@Entity(name = "MarketChangeRow")
@Table(name = "market_revision")
public class MarketRevisionRow {

    @Embeddable
    public record Key(
            @Column(name = "market_id") UUID marketId,
            @Column(name = "revision") int revision) implements Serializable {}

    @EmbeddedId
    private Key key;

    @Column(nullable = false, updatable = false)
    private String state;

    @Column(nullable = false, updatable = false)
    private String actor;

    @Column(nullable = false, updatable = false)
    private String reason;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    @Column(name = "selection_count", nullable = false, updatable = false)
    private int selections;

    protected MarketRevisionRow() {}

    public MarketRevisionRow(Key key, String state, String actor, String reason, Instant recordedAt, int selections) {
        this.key = key;
        this.state = state;
        this.actor = actor;
        this.reason = reason;
        this.recordedAt = recordedAt;
        this.selections = selections;
    }

    public int revision() {
        return key.revision();
    }

    public String state() {
        return state;
    }

    public String actor() {
        return actor;
    }

    public String reason() {
        return reason;
    }

    public Instant recordedAt() {
        return recordedAt;
    }

    public int selections() {
        return selections;
    }
}
