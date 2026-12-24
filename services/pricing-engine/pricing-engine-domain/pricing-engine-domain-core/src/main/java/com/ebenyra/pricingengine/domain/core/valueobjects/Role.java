package com.ebenyra.pricingengine.domain.core.valueobjects;

/** What a selection means to a pricing rule. OTHER is a named outcome that only a manual price can quote. */
public enum Role {
    HOME,
    AWAY,
    DRAW,
    OVER,
    UNDER,
    HOME_OR_DRAW,
    HOME_OR_AWAY,
    DRAW_OR_AWAY,
    OTHER
}
