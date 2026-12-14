package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.recoverycontrol.domain.KeptLiftApproval;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The requests, approvals and authorizations of governed quarantine lifts (ADR-021). All of it is append only: the
 * one thing that is ever added to an authorization is the statement that Transactions applied it.
 */
public interface Lifts {

    /** The newest request that the incident built for a finding. */
    Optional<LiftStatements.Request> latestRequest(UUID incident, String findingId);

    Optional<LiftStatements.Request> request(String requestDigest);

    void keepRequest(LiftStatements.Request request, long logSequence);

    /** Every approval kept for a request, in the order they were kept. */
    List<KeptLiftApproval> approvals(String requestDigest);

    boolean nonceUsed(String nonce);

    void keepApproval(KeptLiftApproval approval, long logSequence);

    /**
     * The authorization of a lift.
     *
     * @param signature Base64 of the signature of the state key
     * @param appliedDigest the digest of the statement by which Transactions said it applied the lift, or null
     */
    record Authorized(LiftStatements.Authorization statement, String signature, String appliedDigest) {

        public boolean applied() {
            return appliedDigest != null;
        }
    }

    /** The one authorization that a finding ever has, in whatever incident it was made. */
    Optional<Authorized> authorizationOf(String findingId);

    void keepAuthorization(Authorized authorization, long logSequence);

    /** @return false when the application was already stated */
    boolean markApplied(UUID incident, String findingId, String appliedDigest, long logSequence);
}
