package com.ebenyra.ledger.domain.service.dto.command;

import java.util.UUID;

/**
 * What the caller says a journal is for (ADR-019), as it was sent. The use case checks it, after the journal itself
 * and the posting key, so that the first error of a request does not change.
 */
public record IntentDeclaration(String intentHash, UUID reservationId) {}
