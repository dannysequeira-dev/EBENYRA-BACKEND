package com.ebenyra.ledger.domain.service.dto.response;

/** A player cash account that has at least one journal line in the scope. */
public record PlayerCashReferenceView(String accountRef, String currency) {}
