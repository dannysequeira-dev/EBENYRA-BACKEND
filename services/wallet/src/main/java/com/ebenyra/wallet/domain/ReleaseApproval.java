package com.ebenyra.wallet.domain;

import java.util.UUID;

/** The second principal's agreement to one release request. */
public record ReleaseApproval(UUID requestId, String approvedBy) {}
