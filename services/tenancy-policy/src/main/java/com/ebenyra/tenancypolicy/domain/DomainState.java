package com.ebenyra.tenancypolicy.domain;

/** Only a verified host resolves. Every state but released holds the host. */
public enum DomainState {
    PENDING_PROOF,
    VERIFIED,
    FAILING,
    RELEASED
}
