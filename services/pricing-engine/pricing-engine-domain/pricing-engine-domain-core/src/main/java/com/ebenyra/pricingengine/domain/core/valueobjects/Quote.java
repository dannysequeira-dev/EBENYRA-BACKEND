package com.ebenyra.pricingengine.domain.core.valueobjects;

/**
 * The offered price of one selection. The fair share is the effective share before margin, and is null when the price
 * was stated by a person and no probability is claimed.
 */
public record Quote(String key, Role role, Odds price, Rational fairShare) {}
