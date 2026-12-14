package com.ebenyra.wallet.domain.core.valueobjects;

import java.util.UUID;

/** The second principal's agreement to one release request. */
public record ReleaseApproval(UUID requestId, String approvedBy) {}
