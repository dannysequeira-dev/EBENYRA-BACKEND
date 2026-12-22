package com.ebenyra.transactions.domain.service.dto.command;

import java.util.List;

/**
 * What the control plane handed back when it authorized a lift, as the caller sends it: the components of the proof
 * that the verification reads, in the same order, and nothing is verified here.
 *
 * @param authorization Base64 of the authorization statement
 * @param authorizationSignature Base64 of its signature with the state key
 */
public record LiftProof(
        String trustDocument,
        String technicalRootKey,
        String technicalSignature,
        String financialRootKey,
        String financialSignature,
        List<Approval> approvals,
        String authorization,
        String authorizationSignature) {

    public LiftProof {
        approvals = approvals == null ? List.of() : List.copyOf(approvals);
    }

    public record Approval(String statement, String signature) {}
}
