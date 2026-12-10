package com.ebenyra.recoverycontrol.domain;

/** One version of one key identifier. */
public record KeyReference(String keyId, int version) {}
