package com.ebenyra.playeraccount.application.port;

import java.util.UUID;

/** Seals identifying values with a versioned key that is not in the database. */
public interface Sealer {

    Records.Sealed seal(String name, String value, UUID accountId);

    String open(Records.Sealed sealed, UUID accountId);
}
