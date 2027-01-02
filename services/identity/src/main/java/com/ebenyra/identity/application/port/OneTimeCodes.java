package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.OptionalLong;

/** Time-based codes (RFC 6238) and recovery codes. */
public interface OneTimeCodes {

    byte[] newSecret();

    /** The secret as an authenticator application takes it. */
    String text(byte[] secret);

    /** The time step for which the code is right now, at most one step away; empty for a wrong code. */
    OptionalLong step(byte[] secret, String code, Instant now);

    String newRecoveryCode();
}
