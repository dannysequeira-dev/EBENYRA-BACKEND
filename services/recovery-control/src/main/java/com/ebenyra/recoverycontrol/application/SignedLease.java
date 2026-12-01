package com.ebenyra.recoverycontrol.application;

/**
 * A state statement and the signature of the state key.
 *
 * @param statement Base64 of the canonical statement
 */
public record SignedLease(String statement, String signature) {}
