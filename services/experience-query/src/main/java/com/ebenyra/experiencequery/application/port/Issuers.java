package com.ebenyra.experiencequery.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.time.Instant;

/** Whether the caller that opened a session may still read that book with the same credential. */
public interface Issuers {

    /** What is kept of a credential to know it again: a digest, never the credential. */
    String fingerprint(String credential);

    boolean stillAuthorized(String caller, String credentialSha256, Scope scope, Instant now, String permission);
}
