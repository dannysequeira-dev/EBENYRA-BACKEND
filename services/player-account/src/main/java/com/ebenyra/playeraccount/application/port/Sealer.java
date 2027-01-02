package com.ebenyra.playeraccount.application.port;

import java.util.UUID;

/** Seals identifying values with a versioned key that is not in the database. */
public interface Sealer {

    Records.Sealed seal(String name, String value, UUID accountId);

    String open(Records.Sealed sealed, UUID accountId);

    /**
     * A keyed digest of private content, for what has to recognise it again without holding it. It names its key
     * version, and without the key nobody can test a guess against it.
     */
    String fingerprint(String content);
}
