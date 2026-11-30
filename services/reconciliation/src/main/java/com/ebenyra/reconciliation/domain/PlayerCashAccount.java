package com.ebenyra.reconciliation.domain;

/** A player cash account with at least one line in the Ledger. */
public record PlayerCashAccount(String accountRef, String currency) {}
