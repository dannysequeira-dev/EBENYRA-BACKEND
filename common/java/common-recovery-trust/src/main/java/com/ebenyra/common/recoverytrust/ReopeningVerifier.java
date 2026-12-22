package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The one verification that a service makes before it accepts that an epoch was opened. The state
 * signature and the challenge are verified by {@link LeaseStatement}. This verifies the rest, against
 * trust roots and a minimum trust version that only the configuration of the service supplies, so
 * the state key alone cannot open it.
 *
 * <p>What it checks: both root signatures over the trust document; that the documents of this
 * environment and deployment are not older than the configured minimum; that no authority key is a
 * root key; that exactly two approvals, one technical and one financial, name this environment,
 * deployment, incident, epoch, checkpoint, evidence and trust document; that their keys belong to
 * their principal, subject and role in the document and verify their signatures; that the two are
 * different principals, subjects and keys; and that the digest of the pair equals the signed
 * {@code authorization}.
 *
 * <p>What it cannot check, and what covers it instead:
 *
 * <ul>
 *   <li>Revocation. Revocations exist only in the control plane. A key that is revoked later is
 *       stopped by the control plane: a compromised key that took part in the opening starts a new
 *       incident, which fences every service. A service never sees a revocation itself, so a
 *       compromised control plane that also holds the state key can present revoked keys. Raising the
 *       configured minimum trust version retires the keys of older documents.
 *   <li>That the approvals were consumed, or that the evidence they name was complete. The control
 *       plane decided that.
 *   <li>That two keys are held by two people.
 * </ul>
 *
 * <p>Expiry is judged at the reopening time that the state signs, never at the time of the lease.
 * Otherwise every service would fence itself when the approvals, which live for up to 24 hours,
 * expire.
 */
public final class ReopeningVerifier {

    private static final String NONE = "-";
    private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");

    /**
     * What the configuration of a service says.
     *
     * @param technicalRoots SHA-256 fingerprints of the accepted technical roots
     * @param financialRoots SHA-256 fingerprints of the accepted financial roots
     * @param minimumTrustVersion the oldest trust document that is accepted
     */
    public record Policy(
            String environment,
            String deployment,
            Set<String> technicalRoots,
            Set<String> financialRoots,
            long minimumTrustVersion) {

        public Policy {
            technicalRoots = Set.copyOf(technicalRoots);
            financialRoots = Set.copyOf(financialRoots);
            if (technicalRoots.isEmpty()
                    || financialRoots.isEmpty()
                    || !technicalRoots.stream()
                            .allMatch(root -> FINGERPRINT.matcher(root).matches())
                    || !financialRoots.stream()
                            .allMatch(root -> FINGERPRINT.matcher(root).matches())
                    || !Collections.disjoint(technicalRoots, financialRoots)
                    || minimumTrustVersion < 1) {
                throw new IllegalArgumentException(
                        "A service needs fingerprints of disjoint technical and financial roots and a minimum"
                                + " trust version of at least 1");
            }
        }
    }

    /** One approval as submitted: Base64 of the canonical statement and of its signature. */
    public record Approval(String statement, String signature) {}

    /** What the control plane sends with a state in which an epoch is open. */
    public record Proof(
            String trustDocument,
            String technicalRootKey,
            String technicalSignature,
            String financialRootKey,
            String financialSignature,
            List<Approval> approvals) {

        public Proof {
            approvals = List.copyOf(approvals);
        }
    }

    private ReopeningVerifier() {}

    static Problem refused(String why) {
        return new Problem(ErrorKind.FORBIDDEN, "RECOVERY_AUTHORIZATION_INVALID", why, false);
    }

    /** The statement of an open epoch that was verified as a whole, or a refusal. */
    public static void verify(LeaseStatement lease, Proof proof, Policy policy) {
        if (!lease.phase().equals("OPEN") || lease.epoch() < 1) {
            throw refused("Only an epoch from the first recovery epoch is opened by an authorization");
        }
        if (proof == null
                || lease.authorization().equals(NONE)
                || lease.reopenedAt().equals(NONE)
                || lease.reopenedLogSequence() < 1) {
            throw refused("An open epoch is stated without its proof");
        }
        Instant reopenedAt = StatementTimes.parse(lease.reopenedAt())
                .orElseThrow(() -> refused("The reopening time is not an RFC 3339 UTC time"));

        RecoveryTrust trust = verifiedTrust(
                proof.trustDocument(),
                proof.technicalRootKey(),
                proof.technicalSignature(),
                proof.financialRootKey(),
                proof.financialSignature(),
                policy);

        if (proof.approvals().size() != 2) {
            throw refused("An opening needs one technical and one financial approval");
        }
        List<Checked> checked = new ArrayList<>();
        for (Approval submitted : proof.approvals()) {
            checked.add(check(submitted, lease, trust, policy, reopenedAt));
        }
        Checked first = checked.get(0);
        Checked second = checked.get(1);
        if (!Set.copyOf(List.of(first.approval().role(), second.approval().role()))
                .equals(Set.of("TECHNICAL", "FINANCIAL"))) {
            throw refused("An opening needs one technical and one financial approval");
        }
        if (first.key().principal().equals(second.key().principal())
                || normalised(first.key().subject())
                        .equals(normalised(second.key().subject()))
                || first.key().keyDigest().equals(second.key().keyDigest())) {
            throw refused("The two approvals need two principals, two subjects and two keys");
        }
        if (!first.approval().evidenceDigest().equals(second.approval().evidenceDigest())
                || !first.approval().checkpointDigest().equals(second.approval().checkpointDigest())
                || !first.approval().controlHead().equals(second.approval().controlHead())) {
            throw refused("The two approvals cover different evidence");
        }
        if (!digestOf(checked.stream().map(c -> c.approval().digest()).toList()).equals(lease.authorization())) {
            throw refused("The approvals are not those that the state names");
        }
    }

    /**
     * The trust document, once both configured roots signed it, when it is of this environment and deployment, not
     * older than the configured minimum, and lists no root as an authority key. Every verification of an approval that
     * a service makes judges the roots through this, so that they all judge them the same way.
     */
    static RecoveryTrust verifiedTrust(
            String trustDocument,
            String technicalRootKey,
            String technicalSignature,
            String financialRootKey,
            String financialSignature,
            Policy policy) {
        byte[] trustBytes = decode(trustDocument);
        String technicalRoot = SignedStatements.keyDigest(technicalRootKey);
        String financialRoot = SignedStatements.keyDigest(financialRootKey);
        if (!policy.technicalRoots().contains(technicalRoot)
                || !policy.financialRoots().contains(financialRoot)
                || !SignedStatements.verifies(trustBytes, technicalSignature, technicalRootKey)
                || !SignedStatements.verifies(trustBytes, financialSignature, financialRootKey)) {
            throw refused("Both configured roots must sign the trust document");
        }
        RecoveryTrust trust = RecoveryTrust.parse(trustBytes);
        if (!trust.environment().equals(policy.environment())
                || !trust.deployment().equals(policy.deployment())) {
            throw refused("The trust document is for another environment or deployment");
        }
        if (trust.version() < policy.minimumTrustVersion()) {
            throw refused("The trust document is older than the minimum that this service accepts");
        }
        Set<String> roots = new HashSet<>(policy.technicalRoots());
        roots.addAll(policy.financialRoots());
        roots.add(technicalRoot);
        roots.add(financialRoot);
        trust.nextRoots().ifPresent(roots::addAll);
        if (trust.keys().stream().anyMatch(key -> roots.contains(key.keyDigest()))) {
            throw refused("A root key cannot be an authority key");
        }
        return trust;
    }

    static byte[] decodeBase64(String text) {
        return decode(text);
    }

    private record Checked(RecoveryApproval approval, RecoveryTrust.Authority key) {}

    private static Checked check(
            Approval submitted, LeaseStatement lease, RecoveryTrust trust, Policy policy, Instant reopenedAt) {
        byte[] bytes = decode(submitted.statement());
        RecoveryApproval approval = RecoveryApproval.parse(bytes);
        if (!approval.action().equals("REOPEN")
                || !approval.environment().equals(policy.environment())
                || !approval.deployment().equals(policy.deployment())
                || !approval.incident().equals(lease.incident())
                || approval.epoch() != lease.epoch()
                || approval.checkpointSequence() != lease.checkpointSequence()
                || approval.trustVersion() != trust.version()) {
            throw refused("An approval is for another action, environment, incident, epoch or trust document");
        }
        RecoveryTrust.Authority key = trust.keys().stream()
                .filter(candidate ->
                        candidate.keyId().equals(approval.keyId()) && candidate.keyVersion() == approval.keyVersion())
                .findFirst()
                .orElseThrow(() -> refused("The trust document does not list the key of an approval"));
        if (!key.principal().equals(approval.principal())
                || !key.subject().equals(approval.subject())
                || !key.role().equals(approval.role())) {
            throw refused("The key belongs to another principal, subject or role");
        }
        if (!SignedStatements.verifies(bytes, submitted.signature(), key.publicKey())) {
            throw refused("The signature of an approval does not verify");
        }
        if (reopenedAt.isBefore(key.notBefore()) || reopenedAt.isAfter(key.notAfter())) {
            throw refused("The key was not valid when the epoch was reopened");
        }
        Duration validity = Duration.between(approval.issuedAt(), approval.expiresAt());
        if (validity.isNegative() || validity.isZero() || validity.compareTo(ApprovalWindow.LONGEST_VALIDITY) > 0) {
            throw refused("An approval is valid for at most 24 hours after its issue");
        }
        if (approval.issuedAt().isAfter(reopenedAt.plus(ApprovalWindow.CLOCK_SKEW))
                || reopenedAt.isAfter(approval.expiresAt().plus(ApprovalWindow.CLOCK_SKEW))) {
            throw refused("An approval was not valid when the epoch was reopened");
        }
        return new Checked(approval, key);
    }

    /** Identifies the pair of approvals: SHA-256 of their sorted statement digests. */
    public static String digestOf(List<String> statementDigests) {
        return Digests.sha256Hex(statementDigests.stream().sorted().collect(Collectors.joining("\n")));
    }

    private static String normalised(String subject) {
        return Normalizer.normalize(subject, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    private static byte[] decode(String text) {
        try {
            return Base64.getDecoder().decode(Optional.ofNullable(text).orElse(""));
        } catch (IllegalArgumentException e) {
            throw refused("A part of the proof is not Base64");
        }
    }
}
