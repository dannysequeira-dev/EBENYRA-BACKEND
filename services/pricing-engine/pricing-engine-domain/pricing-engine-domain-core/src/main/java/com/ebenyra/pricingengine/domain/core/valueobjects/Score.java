package com.ebenyra.pricingengine.domain.core.valueobjects;

/** One hypothetical joint count of the two sides and its share of the probability mass. */
public record Score(int home, int away, long weight) {}
