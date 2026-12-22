package com.ebenyra.transactions.domain.core.valueobjects;

/** An escalation that a later pass made unnecessary because the step was applied. The escalation stays. */
public record EscalationResolution(String escalationId, int pass) {}
