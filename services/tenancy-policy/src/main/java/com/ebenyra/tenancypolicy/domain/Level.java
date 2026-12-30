package com.ebenyra.tenancypolicy.domain;

/** The level of a policy bundle, from general to specific. */
public enum Level {
    PLATFORM,
    JURISDICTION,
    TENANT,
    OPERATOR,
    BOOK,
    BRAND
}
