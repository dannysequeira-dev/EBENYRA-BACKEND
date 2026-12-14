package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.ApprovalWindow;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.SignedStatements;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Whether an approval counts, and whether two of them reopen. Everything is judged again at the
 * moment of reopening: an approval that was good when submitted may no longer be.
 */
public final class ApprovalPolicy {

    /** The longest window between the issue and the expiry of an approval. */
    public static final Duration LONGEST_VALIDITY = ApprovalWindow.LONGEST_VALIDITY;

    /** How far the clock of a signer may differ. */
    public static final Duration CLOCK_SKEW = ApprovalWindow.CLOCK_SKEW;

    private ApprovalPolicy() {}

    /**
     * Refuses an approval that is not bound to exactly the frozen evidence of the current incident,
     * not signed by a key that the current trust document gives to this person in this role, revoked,
     * or outside its own or the key's validity.
     *
     * @return the authority key that signed it
     */
    public static AuthorityKey requireValid(SignedApproval approval, ApprovalContext context) {
        ApprovalStatement statement = approval.statement();
        requireBound(statement, context);
        AuthorityKey key = context.trust().keys().stream()
                .filter(candidate -> candidate.keyId().equals(statement.key().keyId())
                        && candidate.keyVersion() == statement.key().version())
                .findFirst()
                .orElseThrow(() -> invalid("The current trust document does not list this key"));
        if (!key.principalId().equals(statement.principalId())
                || !key.subject().equals(statement.subject())
                || key.role() != statement.role()) {
            throw invalid("The key belongs to another principal, subject or role");
        }
        if (!SignedStatements.verifies(statement.statement().bytes(), approval.signature(), key.publicKey())) {
            throw invalid("The signature does not verify");
        }
        if (context.revoked().contains(statement.key())) {
            throw new Problem(ErrorKind.FORBIDDEN, "KEY_REVOKED", "The key is revoked", false);
        }
        if (context.now().isBefore(key.notBefore()) || context.now().isAfter(key.notAfter())) {
            throw invalid("The key is not valid now");
        }
        requireCurrent(statement, context);
        return key;
    }

    private static void requireBound(ApprovalStatement statement, ApprovalContext context) {
        if (!ApprovalStatement.REOPEN.equals(statement.action())) {
            throw invalid("Only reopening can be approved");
        }
        if (!statement.identity().equals(context.head().identity())) {
            throw invalid("The approval is for another environment or deployment");
        }
        RecoveryIncident incident = context.incident();
        if (!statement.incident().equals(incident.id()) || !statement.epoch().equals(incident.epoch())) {
            throw invalid("The approval is for another incident or epoch");
        }
        EvidenceFreeze freeze = incident.freeze()
                .orElseThrow(() -> Problem.conflict("EVIDENCE_INCOMPLETE", "The evidence is not frozen"));
        RestoreDeclaration declared = incident.declared();
        if (!statement.checkpoint().equals(declared.checkpoint())
                || !statement.checkpointDigest().equals(declared.checkpointDigest())) {
            throw invalid("The approval names another checkpoint");
        }
        if (!statement.evidenceDigest().equals(freeze.digest())) {
            throw invalid("The approval covers other evidence");
        }
        if (!statement.controlHead().equals(freeze.controlHead())) {
            throw invalid("The approval names another control log head");
        }
        if (statement.trustVersion() != context.trust().version()) {
            throw invalid("The approval names a trust document that is not current");
        }
    }

    private static void requireCurrent(ApprovalStatement statement, ApprovalContext context) {
        Duration validity = Duration.between(statement.issuedAt(), statement.expiresAt());
        if (validity.isNegative() || validity.isZero() || validity.compareTo(LONGEST_VALIDITY) > 0) {
            throw invalid("An approval is valid for at most 24 hours after its issue");
        }
        if (statement.issuedAt().isAfter(context.now().plus(CLOCK_SKEW))) {
            throw invalid("The approval is issued in the future");
        }
        if (context.now().isAfter(statement.expiresAt().plus(CLOCK_SKEW))) {
            throw new Problem(ErrorKind.FORBIDDEN, "APPROVAL_EXPIRED", "The approval has expired", false);
        }
    }

    /**
     * Two of two: exactly one technical and one financial approval, each valid now, given by two
     * principals with two subject strings and two keys.
     */
    public static ReopenAuthorization authorize(List<KeptApproval> pending, ApprovalContext context) {
        if (pending.size() != 2) {
            throw invalid("Reopening needs one technical and one financial approval");
        }
        SignedApproval technical = only(pending, AuthorityRole.TECHNICAL);
        SignedApproval financial = only(pending, AuthorityRole.FINANCIAL);
        AuthorityKey first = requireValid(technical, context);
        AuthorityKey second = requireValid(financial, context);
        if (first.principalId().equals(second.principalId())
                || first.normalisedSubject().equals(second.normalisedSubject())
                || first.keyDigest().equals(second.keyDigest())) {
            throw invalid("The two approvals need two principals, two subjects and two keys");
        }
        return new ReopenAuthorization(
                context.incident().id(),
                context.incident().epoch(),
                technical.statement().evidenceDigest(),
                digestOf(List.of(
                        technical.statement().digest(), financial.statement().digest())));
    }

    /**
     * Whether a lift approval counts now (ADR-021). Judged against what the control plane derived from the evidence it
     * kept, and never against what the approval says: the request must be exactly the current one, in the current
     * incident and epoch, and signed by a key that the current trust document gives to this person in this role, not
     * revoked, and inside its own and the key's validity. Everything is judged again when the lift is authorized.
     *
     * @param expected the request that the evidence of the incident gives now, with the control head that it was built on
     * @return the authority key that signed it
     */
    public static AuthorityKey requireValidLift(
            SignedLiftApproval approval, LiftStatements.Request expected, ApprovalContext context) {
        LiftStatements.Approval statement = approval.statement();
        LiftStatements.Request stated = statement.request();
        if (!stated.environment().equals(context.head().identity().environment())
                || !stated.deployment().equals(context.head().identity().deployment())) {
            throw invalid("The approval is for another environment or deployment");
        }
        if (!stated.incident().equals(context.incident().id().toString())
                || stated.epoch() != context.incident().epoch().value()) {
            throw invalid("The approval is for another incident or epoch");
        }
        if (!stated.equals(expected)) {
            // The same quarantine and another basis is a request that a later run made stale; anything else is not
            // the lift that the evidence gives.
            boolean sameQuarantine = stated.findingId().equals(expected.findingId())
                    && stated.quarantineProposal().equals(expected.quarantineProposal())
                    && stated.quarantineAppliedDigest().equals(expected.quarantineAppliedDigest())
                    && stated.scope().equals(expected.scope())
                    && stated.category().equals(expected.category())
                    && stated.quarantineSubject().equals(expected.quarantineSubject())
                    && stated.expectedOperation().equals(expected.expectedOperation())
                    && stated.intentHash().equals(expected.intentHash())
                    && stated.quarantineIncident().equals(expected.quarantineIncident())
                    && stated.quarantineEpoch() == expected.quarantineEpoch();
            throw sameQuarantine
                    ? Problem.conflict(
                            "LIFT_REQUEST_STALE", "The approval names a basis that is no longer the current one")
                    : invalid("The approval is not for the lift that the evidence gives");
        }
        if (statement.trustVersion() != context.trust().version()) {
            throw invalid("The approval names a trust document that is not current");
        }
        AuthorityKey key = context.trust().keys().stream()
                .filter(candidate ->
                        candidate.keyId().equals(statement.keyId()) && candidate.keyVersion() == statement.keyVersion())
                .findFirst()
                .orElseThrow(() -> invalid("The current trust document does not list this key"));
        if (!key.principalId().equals(statement.principal())
                || !key.subject().equals(statement.subject())
                || !key.role().name().equals(statement.role())) {
            throw invalid("The key belongs to another principal, subject or role");
        }
        if (!SignedStatements.verifies(statement.bytes(), approval.signature(), key.publicKey())) {
            throw invalid("The signature does not verify");
        }
        if (context.revoked().contains(new KeyReference(statement.keyId(), (int) statement.keyVersion()))) {
            throw new Problem(ErrorKind.FORBIDDEN, "KEY_REVOKED", "The key is revoked", false);
        }
        if (context.now().isBefore(key.notBefore()) || context.now().isAfter(key.notAfter())) {
            throw invalid("The key is not valid now");
        }
        Duration validity = Duration.between(statement.issuedAt(), statement.expiresAt());
        if (validity.isNegative() || validity.isZero() || validity.compareTo(LONGEST_VALIDITY) > 0) {
            throw invalid("An approval is valid for at most 24 hours after its issue");
        }
        if (statement.issuedAt().isAfter(context.now().plus(CLOCK_SKEW))) {
            throw invalid("The approval is issued in the future");
        }
        if (context.now().isAfter(statement.expiresAt().plus(CLOCK_SKEW))) {
            throw new Problem(ErrorKind.FORBIDDEN, "APPROVAL_EXPIRED", "The approval has expired", false);
        }
        return key;
    }

    /**
     * Two of two for a lift: exactly one technical and one financial approval that count now, given by two principals
     * with two subject strings and two keys, for the same request.
     */
    public static LiftDecision authorizeLift(
            List<SignedLiftApproval> counting, LiftStatements.Request expected, ApprovalContext context) {
        if (counting.size() != 2) {
            throw invalid("A lift needs one technical and one financial approval");
        }
        SignedLiftApproval technical = onlyLift(counting, "TECHNICAL");
        SignedLiftApproval financial = onlyLift(counting, "FINANCIAL");
        AuthorityKey first = requireValidLift(technical, expected, context);
        AuthorityKey second = requireValidLift(financial, expected, context);
        if (first.principalId().equals(second.principalId())
                || first.normalisedSubject().equals(second.normalisedSubject())
                || first.keyDigest().equals(second.keyDigest())) {
            throw invalid("The two approvals need two principals, two subjects and two keys");
        }
        if (technical.statement().nonce().equals(financial.statement().nonce())) {
            throw invalid("The two approvals state the same nonce");
        }
        return new LiftDecision(
                expected.digest(),
                digestOf(List.of(
                        technical.statement().digest(), financial.statement().digest())),
                technical.statement().digest(),
                financial.statement().digest(),
                context.trust().version());
    }

    private static SignedLiftApproval onlyLift(List<SignedLiftApproval> counting, String role) {
        List<SignedLiftApproval> ofRole = counting.stream()
                .filter(approval -> approval.statement().role().equals(role))
                .toList();
        if (ofRole.size() != 1) {
            throw invalid("A lift needs one technical and one financial approval");
        }
        return ofRole.getFirst();
    }

    /** Identifies the pair of approvals: SHA-256 of their sorted statement digests. */
    public static String digestOf(List<String> statementDigests) {
        return Digests.sha256Hex(statementDigests.stream().sorted().collect(Collectors.joining("\n")));
    }

    private static SignedApproval only(List<KeptApproval> pending, AuthorityRole role) {
        List<SignedApproval> ofRole = pending.stream()
                .map(KeptApproval::approval)
                .filter(approval -> approval.statement().role() == role)
                .toList();
        if (ofRole.size() != 1) {
            throw invalid("Reopening needs one technical and one financial approval");
        }
        return ofRole.getFirst();
    }

    private static Problem invalid(String why) {
        return new Problem(ErrorKind.FORBIDDEN, "RECOVERY_AUTHORIZATION_INVALID", why, false);
    }
}
