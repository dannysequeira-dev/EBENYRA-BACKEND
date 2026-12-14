package com.ebenyra.transactions.dataaccess.operation.entities;

import java.util.UUID;

/** An {@code intent_decision} row. An acceptance has no HTTP status, code or message. */
public record IntentDecisionRow(
        UUID tenantId,
        UUID bookId,
        String caller,
        String type,
        String idempotencyKey,
        String payloadHash,
        String outcome,
        Integer httpStatus,
        String code,
        String message) {}
