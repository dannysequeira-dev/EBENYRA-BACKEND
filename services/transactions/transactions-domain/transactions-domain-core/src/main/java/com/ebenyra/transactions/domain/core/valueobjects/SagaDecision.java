package com.ebenyra.transactions.domain.core.valueobjects;

import java.util.UUID;

/** What a saga does with the result of a step. */
public sealed interface SagaDecision {

    record Advance(Step next, UUID journalId, String reference) implements SagaDecision {}

    /** Nothing durable happened, so the operation may be reported as rejected. */
    record Reject(String reason) implements SagaDecision {}

    record Block(String reason) implements SagaDecision {}

    record Retry(String reason) implements SagaDecision {}
}
