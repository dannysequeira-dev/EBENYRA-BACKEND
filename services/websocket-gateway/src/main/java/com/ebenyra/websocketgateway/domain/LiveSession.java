package com.ebenyra.websocketgateway.domain;

import java.time.Instant;
import java.util.UUID;

/** What a connection may read, as S35 states it: one book, until a time. */
public record LiveSession(UUID id, UUID tenantId, UUID bookId, Instant expiresAt, boolean staff) {}
