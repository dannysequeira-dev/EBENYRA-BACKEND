package com.ebenyra.sportsfeedadapter.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** Contract version 1 as sent, by push or by a pulled stream: one flat message that names its own book. */
public record ProviderMessage(
        Integer schemaVersion,
        String providerId,
        UUID tenantId,
        UUID bookId,
        String streamId,
        String messageId,
        Long sequence,
        String cursor,
        Instant observedAt,
        Instant expiresAt,
        String externalEventId,
        String externalMarketId,
        String oddsFormat,
        List<Proposal.Selection> selections,
        String reason,
        String mainLine) {

    public ProviderMessage {
        selections = selections == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(selections));
    }

    @Override
    public List<Proposal.Selection> selections() {
        return Collections.unmodifiableList(selections);
    }

    public Proposal proposal() {
        Proposal.OddsFormat format = null;
        for (Proposal.OddsFormat candidate : Proposal.OddsFormat.values()) {
            if (candidate.name().equals(oddsFormat)) {
                format = candidate;
            }
        }
        if (schemaVersion == null || sequence == null) {
            throw Problem.invalid("INVALID_PROPOSAL", "The schema version and sequence are required");
        }
        return new Proposal(
                schemaVersion,
                providerId,
                streamId,
                messageId,
                sequence,
                cursor,
                observedAt,
                expiresAt,
                externalEventId,
                externalMarketId,
                format,
                selections,
                reason,
                mainLine);
    }

    public boolean names(Scope scope) {
        return scope.tenantId().equals(tenantId) && scope.bookId().equals(bookId);
    }
}
