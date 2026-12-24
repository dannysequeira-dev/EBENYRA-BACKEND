package com.ebenyra.marketcatalog.domain.core.valueobjects;

/** The closed set of typed conditions. There is no expression, script or rule language. */
public enum SpecifierKind {
    DECIMAL,
    BOOLEAN,
    OPTION,
    SIDE,
    PLAYER,
    EVENT_TYPE,
    STATISTIC,
    /** Elapsed whole seconds of the period, as {@code start,end} with the start in and the end out. */
    ELAPSED_INTERVAL
}
