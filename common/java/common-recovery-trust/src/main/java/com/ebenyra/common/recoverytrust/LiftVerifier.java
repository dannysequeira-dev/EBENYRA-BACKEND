package com.ebenyra.common.recoverytrust;

import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The verification that Transactions makes of a lift before it records it, independently of the control plane
 * (ADR-021). It uses the roots and the minimum trust version of the configuration of the service and the public state
 * key, never anything that the control plane or a database says about them.
 *
 * <p>What it checks: both root signatures over the trust document and its freshness (as for a reopening); that exactly
 * two approvals, one technical and one financial, state the same lift request, whose digest they name; that their keys
 * belong to their principal, subject and role in the document, verify their signatures and were valid at the time of
 * the lift; that the two are different principals, subjects and keys; that each is valid at the time of the lift; and
 * that the authorization, signed with the state key, names this request and the digest of exactly these approvals.
 *
 * <p>What it cannot check: revocation (the control plane checked it when it authorized, and a revocation made since is
 * stopped by the control plane, as for a reopening), and what the quarantine and the operation look like in the
 * database. The caller compares the request with its own records, and the database proves the basis again.
 */
public final class LiftVerifier {

    /**
     * What the control plane hands back when it authorized a lift, and what the operator takes to Transactions.
     *
     * @param authorization Base64 of the authorization statement
     * @param authorizationSignature Base64 of its signature with the state key
     */
    public record Proof(
            String trustDocument,
            String technicalRootKey,
            String technicalSignature,
            String financialRootKey,
            String financialSignature,
            List<ReopeningVerifier.Approval> approvals,
            String authorization,
            String authorizationSignature) {

        public Proof {
            approvals = approvals == null ? List.of() : List.copyOf(approvals);
        }
    }

    /**
     * A lift that was verified.
     *
     * @param approvalsDigest the pair of approvals, as {@link ReopeningVerifier#digestOf} identifies it
     */
    public record Verified(
            LiftStatements.Request request,
            String authorizationDigest,
            String approvalsDigest,
            String technicalDigest,
            String financialDigest,
            long trustVersion) {}

    private LiftVerifier() {}

    /**
     * @param stateKey Base64 of the public state key that the service is configured with
     * @param now the clock of the verifying service: expiry is judged at the time of the lift
     */
    public static Verified verify(Proof proof, ReopeningVerifier.Policy policy, String stateKey, Instant now) {
        if (proof == null || proof.authorization() == null || proof.authorizationSignature() == null) {
            throw LiftStatements.refused("A lift is stated with its proof");
        }
        RecoveryTrust trust = ReopeningVerifier.verifiedTrust(
                proof.trustDocument(),
                proof.technicalRootKey(),
                proof.technicalSignature(),
                proof.financialRootKey(),
                proof.financialSignature(),
                policy);
        if (proof.approvals().size() != 2) {
            throw LiftStatements.refused("A lift needs one technical and one financial approval");
        }
        List<Checked> checked = new ArrayList<>();
        for (ReopeningVerifier.Approval submitted : proof.approvals()) {
            checked.add(check(submitted, trust, policy, now));
        }
        Checked first = checked.get(0);
        Checked second = checked.get(1);
        if (!Set.of(first.approval().role(), second.approval().role()).equals(Set.of("TECHNICAL", "FINANCIAL"))) {
            throw LiftStatements.refused("A lift needs one technical and one financial approval");
        }
        if (first.key().principal().equals(second.key().principal())
                || normalised(first.key().subject())
                        .equals(normalised(second.key().subject()))
                || first.key().keyDigest().equals(second.key().keyDigest())) {
            throw LiftStatements.refused("The two approvals need two principals, two subjects and two keys");
        }
        if (!first.approval().requestDigest().equals(second.approval().requestDigest())
                || !first.approval().request().equals(second.approval().request())) {
            throw LiftStatements.refused("The two approvals cover different lifts");
        }
        if (first.approval().nonce().equals(second.approval().nonce())) {
            throw LiftStatements.refused("The two approvals state the same nonce");
        }
        LiftStatements.Request request = first.approval().request();
        String approvals = ReopeningVerifier.digestOf(
                List.of(first.approval().digest(), second.approval().digest()));

        byte[] authorizationBytes = ReopeningVerifier.decodeBase64(proof.authorization());
        if (!SignedStatements.verifies(authorizationBytes, proof.authorizationSignature(), stateKey)) {
            throw LiftStatements.refused("The state key did not sign the authorization");
        }
        LiftStatements.Authorization authorization = LiftStatements.Authorization.parse(authorizationBytes);
        Checked technical = first.approval().role().equals("TECHNICAL") ? first : second;
        Checked financial = technical == first ? second : first;
        if (!authorization.environment().equals(policy.environment())
                || !authorization.deployment().equals(policy.deployment())
                || !authorization.incident().equals(request.incident())
                || authorization.epoch() != request.epoch()
                || !authorization.findingId().equals(request.findingId())
                || !authorization.liftRequest().equals(first.approval().requestDigest())
                || !authorization.approvals().equals(approvals)
                || !authorization.technical().equals(technical.approval().digest())
                || !authorization.financial().equals(financial.approval().digest())
                || authorization.trustVersion() != trust.version()) {
            throw LiftStatements.refused("The authorization is not for these approvals and this lift");
        }
        return new Verified(
                request,
                authorization.digest(),
                approvals,
                technical.approval().digest(),
                financial.approval().digest(),
                trust.version());
    }

    private record Checked(LiftStatements.Approval approval, RecoveryTrust.Authority key) {}

    private static Checked check(
            ReopeningVerifier.Approval submitted, RecoveryTrust trust, ReopeningVerifier.Policy policy, Instant now) {
        byte[] bytes = ReopeningVerifier.decodeBase64(submitted.statement());
        LiftStatements.Approval approval = LiftStatements.Approval.parse(bytes);
        LiftStatements.Request request = approval.request();
        if (!request.environment().equals(policy.environment())
                || !request.deployment().equals(policy.deployment())
                || approval.trustVersion() != trust.version()) {
            throw LiftStatements.refused("An approval is for another environment, deployment or trust document");
        }
        RecoveryTrust.Authority key = trust.keys().stream()
                .filter(candidate ->
                        candidate.keyId().equals(approval.keyId()) && candidate.keyVersion() == approval.keyVersion())
                .findFirst()
                .orElseThrow(() -> LiftStatements.refused("The trust document does not list the key of an approval"));
        if (!key.principal().equals(approval.principal())
                || !key.subject().equals(approval.subject())
                || !key.role().equals(approval.role())) {
            throw LiftStatements.refused("The key belongs to another principal, subject or role");
        }
        if (!SignedStatements.verifies(bytes, submitted.signature(), key.publicKey())) {
            throw LiftStatements.refused("The signature of an approval does not verify");
        }
        if (now.isBefore(key.notBefore()) || now.isAfter(key.notAfter())) {
            throw LiftStatements.refused("The key was not valid at the time of the lift");
        }
        Duration validity = Duration.between(approval.issuedAt(), approval.expiresAt());
        if (validity.isNegative() || validity.isZero() || validity.compareTo(ApprovalWindow.LONGEST_VALIDITY) > 0) {
            throw LiftStatements.refused("An approval is valid for at most 24 hours after its issue");
        }
        if (approval.issuedAt().isAfter(now.plus(ApprovalWindow.CLOCK_SKEW))) {
            throw LiftStatements.refused("An approval is issued in the future");
        }
        if (now.isAfter(approval.expiresAt().plus(ApprovalWindow.CLOCK_SKEW))) {
            throw LiftStatements.refused("An approval has expired");
        }
        return new Checked(approval, key);
    }

    private static String normalised(String subject) {
        return Normalizer.normalize(subject, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }
}
