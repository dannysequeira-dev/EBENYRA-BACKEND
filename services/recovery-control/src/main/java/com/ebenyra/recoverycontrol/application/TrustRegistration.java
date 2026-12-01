package com.ebenyra.recoverycontrol.application;

/** A registered trust document and the control log entry that records it. */
public record TrustRegistration(int version, String digest, long logSequence) {}
