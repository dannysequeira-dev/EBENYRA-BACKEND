package com.ebenyra.infrastructure.platform;

/** The error envelope shared by every HTTP API. */
public record ApiError(String code, String message, String correlationId, boolean retryable) {}
