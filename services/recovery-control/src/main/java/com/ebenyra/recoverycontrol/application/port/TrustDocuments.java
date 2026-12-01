package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.CurrentTrust;
import com.ebenyra.recoverycontrol.domain.VerifiedTrustDocument;
import java.util.Optional;

/** Every accepted trust document with the signatures that made it valid. */
public interface TrustDocuments {

    Optional<CurrentTrust> latest();

    void keep(VerifiedTrustDocument document, long logSequence);
}
