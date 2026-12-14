package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import java.util.UUID;

/** A refused or denied step that nothing repairs automatically. A person decides what happens to it. */
public record Escalation(
        String id, UUID incidentId, long epoch, String owner, UUID operationId, String step, String reason) {

    public static Escalation of(UUID incidentId, long epoch, String owner, UUID operationId, Step step, String reason) {
        String clean = reason == null || reason.isBlank() ? "UNSPECIFIED" : reason.replaceAll("[^A-Za-z0-9._+-]", "_");
        return new Escalation(
                DerivedId.of("escalation/1", incidentId, owner, operationId, step.name())
                        .toString(),
                incidentId,
                epoch,
                owner,
                operationId,
                step.name(),
                clean.substring(0, Math.min(clean.length(), 64)));
    }
}
