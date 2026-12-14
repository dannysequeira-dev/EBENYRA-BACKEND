package com.ebenyra.transactions.domain.core.entities;

import java.util.UUID;

/**
 * The closure of a quarantine (ADR-021): an append-only record that the original finding is resolved, bound to the
 * two approvals and the authorization that allowed it. It changes the reported status of the quarantine and nothing
 * else: it never deletes the quarantine, and {@link Quarantine#requireAllows} does not read it.
 *
 * @param liftIncidentId the incident in which the lift happened, which may be later than that of the quarantine
 * @param scope {@code tenant.book} of the operation that completed by its recorded intent
 * @param basisRunDigest the digest that the later run states for itself
 */
public record QuarantineLift(
        String findingId,
        UUID liftIncidentId,
        long liftEpoch,
        String disposition,
        String scope,
        String liftRequestDigest,
        String authorizationDigest,
        String approvalsDigest,
        String technicalDigest,
        String financialDigest,
        String basisRunDigest,
        long basisRunSequence,
        long trustVersion) {

    /** The reported status of a quarantine: a lift changes this and nothing the guard reads. */
    public enum Status {
        ACTIVE,
        LIFTED
    }
}
