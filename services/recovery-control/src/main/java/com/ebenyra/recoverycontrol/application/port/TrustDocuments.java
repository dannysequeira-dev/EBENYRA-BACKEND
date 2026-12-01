package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.CurrentTrust;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.VerifiedTrustDocument;
import java.util.Optional;

/** Every accepted trust document with the signatures that made it valid. */
public interface TrustDocuments {

    Optional<CurrentTrust> latest();

    void keep(VerifiedTrustDocument document, long logSequence);

    /** A registered document with its signatures, to be verified again. */
    Optional<SignedTrustDocument> signed(int version);
}
