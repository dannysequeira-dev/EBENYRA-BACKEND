package com.ebenyra.tenancypolicy.domain;

import java.util.UUID;

/** A brand of one book. */
public record Brand(UUID tenantId, UUID bookId, UUID id, String name, PartyState state, long version) {}
