package com.ebenyra.tenancypolicy.domain;

/** Lifecycle of a tenant. */
public enum TenantState {
    PROVISIONING,
    ACTIVE,
    SUSPENDED,
    CLOSED
}
