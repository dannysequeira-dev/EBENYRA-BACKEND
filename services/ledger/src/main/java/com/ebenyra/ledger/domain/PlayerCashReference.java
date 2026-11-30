package com.ebenyra.ledger.domain;

/** A player cash account that has at least one journal line in the scope. */
public record PlayerCashReference(String accountRef, String currency) {}
