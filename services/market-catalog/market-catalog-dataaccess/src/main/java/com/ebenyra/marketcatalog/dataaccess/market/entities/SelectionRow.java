package com.ebenyra.marketcatalog.dataaccess.market.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.util.UUID;

@Entity(name = "MarketSelectionRow")
@Table(name = "market_selection")
public class SelectionRow {

    @Embeddable
    public record Key(
            @Column(name = "market_id") UUID marketId,
            @Column(name = "selection_key") String selectionKey) implements Serializable {}

    @EmbeddedId
    private Key key;

    @Column(updatable = false)
    private String outcome;

    @Column(name = "participant_id", updatable = false)
    private UUID participantId;

    @Column(nullable = false, updatable = false)
    private int ordinal;

    protected SelectionRow() {}

    public SelectionRow(Key key, String outcome, UUID participantId, int ordinal) {
        this.key = key;
        this.outcome = outcome;
        this.participantId = participantId;
        this.ordinal = ordinal;
    }

    public UUID marketId() {
        return key.marketId();
    }

    public String outcome() {
        return outcome;
    }

    public UUID participantId() {
        return participantId;
    }
}
