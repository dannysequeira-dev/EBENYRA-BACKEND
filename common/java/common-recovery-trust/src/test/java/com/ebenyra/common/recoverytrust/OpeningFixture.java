package com.ebenyra.common.recoverytrust;

import com.ebenyra.common.domain.identity.Digests;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * An authorized reopening as the control plane would send it, built from keys that are generated for
 * each run. A test changes one field and asks the verifier to refuse it. The times are fixed in the
 * past, so that nothing depends on the clock of the test.
 */
public final class OpeningFixture {

    public static final String ENVIRONMENT = "sandbox";
    public static final String DEPLOYMENT = "local-test";

    /** A key pair that exists only for this run. */
    public static final class Key {

        private final KeyPair pair;

        public Key() {
            try {
                this.pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        public String publicKey() {
            return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        }

        String documentKey() {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(pair.getPublic().getEncoded());
        }

        public String fingerprint() {
            return SignedStatements.keyDigest(publicKey());
        }

        public String sign(byte[] bytes) {
            try {
                Signature signer = Signature.getInstance("Ed25519");
                signer.initSign(pair.getPrivate());
                signer.update(bytes);
                return Base64.getEncoder().encodeToString(signer.sign());
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public final Key technicalRoot = new Key();
    public final Key financialRoot = new Key();
    public final Key alice = new Key();
    public final Key bob = new Key();
    public final Key state = new Key();

    public Instant reopenedAt = Instant.parse("2020-06-01T12:00:00Z");
    public String incident = UUID.randomUUID().toString();
    public long epoch = 1;
    public long trustVersion = 1;
    public String authorizationOverride;
    public Key technicalSigner = alice;
    public Key financialSigner = bob;
    public Key trustSignerTechnical = technicalRoot;
    public Key trustSignerFinancial = financialRoot;
    public Optional<List<String>> nextRoots = Optional.empty();
    public final Map<String, String> technical = new LinkedHashMap<>();
    public final Map<String, String> financial = new LinkedHashMap<>();
    public final List<Map<String, String>> blocks = new ArrayList<>();
    public int nonces;

    public OpeningFixture() {
        blocks.add(block("alice", "subject-a", "TECHNICAL", "key-a", alice));
        blocks.add(block("bob", "subject-b", "FINANCIAL", "key-b", bob));
        approval(technical, "TECHNICAL", "alice", "subject-a", "key-a");
        approval(financial, "FINANCIAL", "bob", "subject-b", "key-b");
    }

    private static String time(Instant time) {
        return time.toString();
    }

    public Map<String, String> block(String principal, String subject, String role, String keyId, Key key) {
        Map<String, String> block = new LinkedHashMap<>();
        block.put("principal", principal);
        block.put("subject", subject);
        block.put("role", role);
        block.put("key-id", keyId);
        block.put("key-version", "1");
        block.put("public-key", key.documentKey());
        block.put("not-before", "2020-01-01T00:00:00Z");
        block.put("not-after", "2021-01-01T00:00:00Z");
        return block;
    }

    private void approval(Map<String, String> fields, String role, String principal, String subject, String keyId) {
        fields.put("environment", ENVIRONMENT);
        fields.put("deployment", DEPLOYMENT);
        fields.put("action", "REOPEN");
        fields.put("incident", incident);
        fields.put("epoch", Long.toString(epoch));
        fields.put("checkpoint-sequence", "0");
        fields.put("checkpoint-digest", "-");
        fields.put("evidence-digest", "d".repeat(64));
        fields.put("control-head", "9:" + "c".repeat(64));
        fields.put("role", role);
        fields.put("principal", principal);
        fields.put("subject", subject);
        fields.put("key-id", keyId);
        fields.put("key-version", "1");
        fields.put("trust-version", Long.toString(trustVersion));
        fields.put("nonce", String.format("%032x", ++nonces));
        fields.put("issued-at", time(reopenedAt.minusSeconds(3600)));
        fields.put("expires-at", time(reopenedAt.plusSeconds(3600)));
    }

    private static byte[] render(String type, Map<String, String> fields) {
        List<CanonicalStatement.Field> list = new ArrayList<>();
        fields.forEach((name, value) -> list.add(new CanonicalStatement.Field(name, value)));
        return new CanonicalStatement(type, list).bytes();
    }

    public byte[] trustBytes() {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(new CanonicalStatement.Field("environment", ENVIRONMENT));
        fields.add(new CanonicalStatement.Field("deployment", DEPLOYMENT));
        fields.add(new CanonicalStatement.Field("version", Long.toString(trustVersion)));
        fields.add(new CanonicalStatement.Field("previous-digest", "0".repeat(64)));
        for (Map<String, String> block : blocks) {
            block.forEach((name, value) -> fields.add(new CanonicalStatement.Field(name, value)));
        }
        nextRoots.ifPresent(roots -> {
            fields.add(new CanonicalStatement.Field("next-technical-root", roots.get(0)));
            fields.add(new CanonicalStatement.Field("next-financial-root", roots.get(1)));
        });
        return new CanonicalStatement(RecoveryTrust.TYPE, fields).bytes();
    }

    public byte[] technicalBytes() {
        return render(RecoveryApproval.TYPE, technical);
    }

    public byte[] financialBytes() {
        return render(RecoveryApproval.TYPE, financial);
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }

    public ReopeningVerifier.Approval technicalApproval() {
        return new ReopeningVerifier.Approval(base64(technicalBytes()), technicalSigner.sign(technicalBytes()));
    }

    public ReopeningVerifier.Approval financialApproval() {
        return new ReopeningVerifier.Approval(base64(financialBytes()), financialSigner.sign(financialBytes()));
    }

    public ReopeningVerifier.Proof proof(List<ReopeningVerifier.Approval> approvals) {
        byte[] trust = trustBytes();
        return new ReopeningVerifier.Proof(
                base64(trust),
                technicalRoot.publicKey(),
                trustSignerTechnical.sign(trust),
                financialRoot.publicKey(),
                trustSignerFinancial.sign(trust),
                approvals);
    }

    public ReopeningVerifier.Proof proof() {
        return proof(List.of(technicalApproval(), financialApproval()));
    }

    public ReopeningVerifier.Policy policy(long minimumTrustVersion) {
        return new ReopeningVerifier.Policy(
                ENVIRONMENT,
                DEPLOYMENT,
                Set.of(technicalRoot.fingerprint()),
                Set.of(financialRoot.fingerprint()),
                minimumTrustVersion);
    }

    public ReopeningVerifier.Policy policy() {
        return policy(1);
    }

    /** The signed state of an open epoch, naming the approvals that opened it. */
    public LeaseStatement openLease(String challenge) {
        String authorization = authorizationOverride != null
                ? authorizationOverride
                : ReopeningVerifier.digestOf(
                        List.of(Digests.sha256Hex(technicalBytes()), Digests.sha256Hex(financialBytes())));
        return new LeaseStatement(
                ENVIRONMENT,
                DEPLOYMENT,
                "wallet",
                challenge,
                "2020-06-01T12:00:00.000Z",
                10_000,
                epoch,
                "OPEN",
                true,
                incident,
                0,
                "9:" + "c".repeat(64),
                trustVersion,
                authorization,
                time(reopenedAt),
                7,
                epoch,
                0);
    }

    /** The signed state of an epoch that is not open. */
    public LeaseStatement plain(String challenge, long atEpoch, String phase) {
        return new LeaseStatement(
                ENVIRONMENT,
                DEPLOYMENT,
                "wallet",
                challenge,
                "2020-06-01T12:00:00.000Z",
                10_000,
                atEpoch,
                phase,
                false,
                atEpoch == 0 ? "-" : incident,
                0,
                "9:" + "c".repeat(64),
                1,
                "-",
                "-",
                0,
                atEpoch,
                0);
    }
}
