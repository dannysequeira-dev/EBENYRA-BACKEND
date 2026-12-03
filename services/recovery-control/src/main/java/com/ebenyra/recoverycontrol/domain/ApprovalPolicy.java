package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.ApprovalWindow;
import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.ErrorKind;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.SignedStatements;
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
