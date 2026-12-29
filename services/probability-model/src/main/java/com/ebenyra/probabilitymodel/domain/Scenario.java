package com.ebenyra.probabilitymodel.domain;

/** One joint outcome of the two counts, with its share of the mass in units of the denominator. */
public record Scenario(int home, int away, long weight) {}
