package com.ebenyra.recoverycontrol.application;

import com.ebenyra.recoverycontrol.application.port.ControlClock;
import com.ebenyra.recoverycontrol.application.port.Revocations;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.domain.ApprovalContext;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.RecoveryIncident;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.VerifiedTrustDocument;

/**
 * Who may approve now. The stored trust document is verified again against the configured roots every
 * time, so a row written into the database by other means grants nothing.
 */
public class CurrentAuthorities {

    private final TrustDocuments documents;
    private final TrustAnchors anchors;
    private final Revocations revocations;
    private final ControlClock clock;

    public CurrentAuthorities(
            TrustDocuments documents, TrustAnchors anchors, Revocations revocations, ControlClock clock) {
        this.documents = documents;
        this.anchors = anchors;
        this.revocations = revocations;
        this.clock = clock;
    }

    VerifiedTrustDocument trust(int version) {
        return signedTrust(version).verify(anchors.accepted());
    }

    SignedTrustDocument signedTrust(int version) {
        return documents
                .signed(version)
                .orElseThrow(() -> new IllegalStateException("Trust document " + version + " is missing"));
    }

    ApprovalContext context(ControlHead head, RecoveryIncident incident) {
        return new ApprovalContext(
                head, incident, trust(head.trustVersion()).document(), revocations.revoked(), clock.now());
    }
}
