package com.ebenyra.experiencequery.domain;

/** Whether what is shown may still be taken as current. A view being rebuilt is not read at all. */
public enum Freshness {
    CURRENT,
    STALE
}
