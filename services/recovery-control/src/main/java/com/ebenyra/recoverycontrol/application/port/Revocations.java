package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.KeyReference;
import com.ebenyra.recoverycontrol.domain.RevocationStatement;
import java.util.Optional;
import java.util.Set;

/** Recorded revocations. They are never removed. */
public interface Revocations {

    Set<KeyReference> revoked();

    boolean recorded(KeyReference key, RevocationStatement.Reason reason);

    /** The digest of the statement that used the nonce. */
    Optional<String> statementWithNonce(String nonce);

    /** @param signature Base64, already verified */
    void keep(RevocationStatement statement, String signature, long logSequence);
}
