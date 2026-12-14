package com.ebenyra.recoverycontrol.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.AuthorityKeys;
import com.ebenyra.recoverycontrol.application.port.ControlHeads;
import com.ebenyra.recoverycontrol.application.port.ControlLog;
import com.ebenyra.recoverycontrol.application.port.TrustAnchors;
import com.ebenyra.recoverycontrol.application.port.TrustDocuments;
import com.ebenyra.recoverycontrol.domain.AuthorityKey;
import com.ebenyra.recoverycontrol.domain.ControlHead;
import com.ebenyra.recoverycontrol.domain.ControlIdentity;
import com.ebenyra.recoverycontrol.domain.CurrentTrust;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import com.ebenyra.recoverycontrol.domain.VerifiedTrustDocument;
import java.util.List;
import java.util.Optional;

/** Registers trust documents. Their authority comes from the two root signatures, not the caller. */
public class TrustRegistryService {

    private static final String LOG_KIND = "TRUST_DOCUMENT";

    private final ControlHeads heads;
    private final ControlLog log;
    private final TrustDocuments documents;
    private final AuthorityKeys keys;
    private final TrustAnchors anchors;
    private final ApprovalVoiding voiding;
    private final UnitOfWork transaction;
    private final ControlIdentity served;

    public TrustRegistryService(
            ControlHeads heads,
            ControlLog log,
            TrustDocuments documents,
            AuthorityKeys keys,
            TrustAnchors anchors,
            ApprovalVoiding voiding,
            UnitOfWork transaction,
            ControlIdentity served) {
        this.heads = heads;
        this.log = log;
        this.documents = documents;
        this.keys = keys;
        this.anchors = anchors;
        this.voiding = voiding;
        this.transaction = transaction;
        this.served = served;
    }

    /**
     * Repeating the current document changes nothing. The log entry, the document, its keys and the
     * head commit together.
     */
    public TrustRegistration register(SignedTrustDocument signed, String actor) {
        VerifiedTrustDocument verified = signed.verify(anchors.accepted());
        TrustDocument document = verified.document();
        if (!new ControlIdentity(document.environment(), document.deployment()).equals(served)) {
            throw Problem.invalid("INVALID_TRUST_DOCUMENT", "The document is for another environment or deployment");
        }
        return transaction.call(() -> {
            // Holds back every other registration, including the first one, until commit.
            Optional<ControlHead> head = heads.lock();
            head.ifPresent(existing -> existing.requireServes(served));
            Optional<CurrentTrust> current = documents.latest();
            if (current.isPresent() && current.get().digest().equals(document.digest())) {
                return new TrustRegistration(
                        document.version(), document.digest(), current.get().logSequence());
            }
            List<AuthorityKey> added = verified.succeed(current, keys.all());
            long sequence = log.enter(LOG_KIND, signed.bytes(), actor);
            documents.keep(verified, sequence);
            keys.register(added, document.version());
            // An approval names the trust document it was made under.
            voiding.voidPending(approval -> true, "TRUST_CHANGED", actor);
            if (head.isEmpty()) {
                heads.open(served, document.version(), sequence);
            } else {
                heads.advanceTrust(document.version(), sequence);
            }
            return new TrustRegistration(document.version(), document.digest(), sequence);
        });
    }
}
