package com.ebenyra.sportscatalog.domain;

/** What a catalog entry is, and what kind of entry it belongs to. */
public enum CatalogKind {
    SPORT,
    COMPETITION,
    SEASON,
    PARTICIPANT;

    /** The kind of the parent; null for a sport, which has none. */
    public CatalogKind parent() {
        return switch (this) {
            case SPORT -> null;
            case COMPETITION, PARTICIPANT -> SPORT;
            case SEASON -> COMPETITION;
        };
    }
}
