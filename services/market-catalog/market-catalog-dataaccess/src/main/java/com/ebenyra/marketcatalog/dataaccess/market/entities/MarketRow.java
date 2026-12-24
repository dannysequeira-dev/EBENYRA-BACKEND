package com.ebenyra.marketcatalog.dataaccess.market.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity(name = "MarketRow")
@Table(name = "market")
@DynamicUpdate
public class MarketRow {

    /** The stored values; specifiers is the JSON document of the typed conditions. */
    public record Values(
            UUID id,
            UUID tenantId,
            UUID eventId,
            int eventRevision,
            UUID typeId,
            int typeRevision,
            UUID templateId,
            int templateRevision,
            UUID sportId,
            int sportRevision,
            String periodCode,
            String specifiers,
            String specifierKey,
            String ruleContractId,
            int ruleContractVersion,
            String state,
            int revision) {}

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;

    @Column(name = "event_revision", nullable = false, updatable = false)
    private int eventRevision;

    @Column(name = "type_id", nullable = false, updatable = false)
    private UUID typeId;

    @Column(name = "type_revision", nullable = false, updatable = false)
    private int typeRevision;

    @Column(name = "template_id", nullable = false, updatable = false)
    private UUID templateId;

    @Column(name = "template_revision", nullable = false, updatable = false)
    private int templateRevision;

    @Column(name = "sport_id", nullable = false, updatable = false)
    private UUID sportId;

    @Column(name = "sport_revision", nullable = false, updatable = false)
    private int sportRevision;

    @Column(name = "period_code", nullable = false, updatable = false)
    private String periodCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false)
    private String specifiers;

    @Column(name = "specifier_key", nullable = false, updatable = false)
    private String specifierKey;

    @Column(name = "rule_contract_id", nullable = false, updatable = false)
    private String ruleContractId;

    @Column(name = "rule_contract_version", nullable = false, updatable = false)
    private int ruleContractVersion;

    @Column(nullable = false)
    private String state;

    @Column(nullable = false)
    private int revision;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "changed_by", nullable = false)
    private String changedBy;

    @Column(name = "change_reason", nullable = false)
    private String changeReason;

    protected MarketRow() {}

    public MarketRow(Values values, String actor, String reason) {
        id = values.id();
        tenantId = values.tenantId();
        eventId = values.eventId();
        eventRevision = values.eventRevision();
        typeId = values.typeId();
        typeRevision = values.typeRevision();
        templateId = values.templateId();
        templateRevision = values.templateRevision();
        sportId = values.sportId();
        sportRevision = values.sportRevision();
        periodCode = values.periodCode();
        specifiers = values.specifiers();
        specifierKey = values.specifierKey();
        ruleContractId = values.ruleContractId();
        ruleContractVersion = values.ruleContractVersion();
        createdBy = actor;
        change(values.state(), values.revision(), actor, reason);
    }

    public final void change(String nextState, int nextRevision, String actor, String reason) {
        state = nextState;
        revision = nextRevision;
        changedBy = actor;
        changeReason = reason;
    }

    public Values values() {
        return new Values(
                id,
                tenantId,
                eventId,
                eventRevision,
                typeId,
                typeRevision,
                templateId,
                templateRevision,
                sportId,
                sportRevision,
                periodCode,
                specifiers,
                specifierKey,
                ruleContractId,
                ruleContractVersion,
                state,
                revision);
    }
}
