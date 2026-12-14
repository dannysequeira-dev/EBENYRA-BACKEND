package com.ebenyra.transactions.domain.service.services;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import com.ebenyra.common.recoverytrust.SignedStatements;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Two authorities, two roots and a state key that exist only for one test, and the lift that they authorize. */
final class LiftProofFixture {

    static final String ENVIRONMENT = "sandbox";
    static final String DEPLOYMENT = "unit";
    static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    static final class Key {
        private final KeyPair pair;

        Key() {
            try {
                pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        String publicKey() {
            return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        }

        String documentKey() {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(pair.getPublic().getEncoded());
        }

        String sign(byte[] bytes) {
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

    final Key technicalRoot = new Key();
    final Key financialRoot = new Key();
    final Key alice = new Key();
    final Key bob = new Key();
    final Key state = new Key();

    ReopeningVerifier.Policy policy() {
        return new ReopeningVerifier.Policy(
                ENVIRONMENT,
                DEPLOYMENT,
                Set.of(SignedStatements.keyDigest(technicalRoot.publicKey())),
                Set.of(SignedStatements.keyDigest(financialRoot.publicKey())),
                1);
    }

    QuarantineLiftServiceImpl.Trust trust() {
        return new QuarantineLiftServiceImpl.Trust(policy(), state.publicKey());
    }

    private byte[] trustBytes() {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        fields.add(new CanonicalStatement.Field("environment", ENVIRONMENT));
        fields.add(new CanonicalStatement.Field("deployment", DEPLOYMENT));
        fields.add(new CanonicalStatement.Field("version", "1"));
        fields.add(new CanonicalStatement.Field("previous-digest", "0".repeat(64)));
        block(fields, "alice", "subject-a", "TECHNICAL", "key-a", alice);
        block(fields, "bob", "subject-b", "FINANCIAL", "key-b", bob);
        return new CanonicalStatement("ebenyra-recovery-trust/1", fields).bytes();
    }

    private static void block(
            List<CanonicalStatement.Field> fields, String principal, String subject, String role, String id, Key key) {
        fields.add(new CanonicalStatement.Field("principal", principal));
        fields.add(new CanonicalStatement.Field("subject", subject));
        fields.add(new CanonicalStatement.Field("role", role));
        fields.add(new CanonicalStatement.Field("key-id", id));
        fields.add(new CanonicalStatement.Field("key-version", "1"));
        fields.add(new CanonicalStatement.Field("public-key", key.documentKey()));
        fields.add(new CanonicalStatement.Field("not-before", "2026-01-01T00:00:00Z"));
        fields.add(new CanonicalStatement.Field("not-after", "2027-01-01T00:00:00Z"));
    }

    /** The request that the control plane would build for this quarantine. */
    static LiftStatements.Request request(Quarantine quarantine, UUID incident, long epoch, String scope) {
        String proposal = Digests.sha256Hex(String.join(
                ":",
                quarantine.category().name(),
                quarantine.subject().toString(),
                quarantine.expectedOperation().toString(),
                quarantine.intentHash()));
        String applied = Digests.sha256Hex(RecoveryStatements.quarantineApplied(quarantine));
        return new LiftStatements.Request(
                ENVIRONMENT,
                DEPLOYMENT,
                incident.toString(),
                epoch,
                quarantine.incidentId().toString(),
                quarantine.epoch(),
                quarantine.findingId(),
                scope,
                quarantine.category().name(),
                quarantine.subject().toString(),
                quarantine.expectedOperation().toString(),
                quarantine.intentHash(),
                proposal,
                applied,
                LiftStatements.ORIGINAL_INTENT_RESOLVED,
                "run-2",
                2,
                "d".repeat(64),
                1,
                "5:" + "e".repeat(64));
    }

    /** Both approvals valid from an hour before NOW to an hour after it, and the authorization over them. */
    LiftProof proof(LiftStatements.Request request) {
        byte[] technical = LiftStatements.Approval.bytes(
                request,
                "TECHNICAL",
                "alice",
                "subject-a",
                "key-a",
                1,
                1,
                "1".repeat(32),
                NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));
        byte[] financial = LiftStatements.Approval.bytes(
                request,
                "FINANCIAL",
                "bob",
                "subject-b",
                "key-b",
                1,
                1,
                "2".repeat(32),
                NOW.minusSeconds(3600),
                NOW.plusSeconds(3600));
        String technicalDigest = Digests.sha256Hex(technical);
        String financialDigest = Digests.sha256Hex(financial);
        byte[] authorization = LiftStatements.Authorization.bytes(
                ENVIRONMENT,
                DEPLOYMENT,
                request.incident(),
                request.epoch(),
                request.findingId(),
                request.digest(),
                ReopeningVerifier.digestOf(List.of(technicalDigest, financialDigest)),
                technicalDigest,
                financialDigest,
                1,
                NOW);
        byte[] trust = trustBytes();
        Base64.Encoder base64 = Base64.getEncoder();
        return new LiftProof(
                base64.encodeToString(trust),
                technicalRoot.publicKey(),
                technicalRoot.sign(trust),
                financialRoot.publicKey(),
                financialRoot.sign(trust),
                List.of(
                        new LiftProof.Approval(base64.encodeToString(technical), alice.sign(technical)),
                        new LiftProof.Approval(base64.encodeToString(financial), bob.sign(financial))),
                base64.encodeToString(authorization),
                state.sign(authorization));
    }
}
