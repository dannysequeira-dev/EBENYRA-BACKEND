package com.ebenyra.recoverycontrol;

import com.ebenyra.common.recoverytrust.CanonicalStatement;
import com.ebenyra.common.recoverytrust.SignedStatements;
import com.ebenyra.recoverycontrol.domain.AuthorityRole;
import com.ebenyra.recoverycontrol.domain.SignedTrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustDocument;
import com.ebenyra.recoverycontrol.domain.TrustRoots;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * Writes and signs trust documents with keys that are generated for each run. It stands for the
 * people who hold the keys: no production code can sign, and no private key is stored.
 */
public final class TrustFixtures {

    public static final String ENVIRONMENT = "sandbox";
    public static final String DEPLOYMENT = "local-test";

    private TrustFixtures() {}

    public static final class Signer {

        private final KeyPair keys;

        private Signer(KeyPair keys) {
            this.keys = keys;
        }

        public String publicKey() {
            return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
        }

        /** The form that a trust document carries. */
        public String documentKey() {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(keys.getPublic().getEncoded());
        }

        public String fingerprint() {
            return SignedStatements.keyDigest(publicKey());
        }

        public String sign(byte[] bytes) {
            try {
                Signature signer = Signature.getInstance("Ed25519");
                signer.initSign(keys.getPrivate());
                signer.update(bytes);
                return Base64.getEncoder().encodeToString(signer.sign());
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    public static Signer signer() {
        try {
            return new Signer(KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One key block, with its values as text so that a test can write a wrong one. */
    public record Block(
            String principal,
            String subject,
            String role,
            String keyId,
            String keyVersion,
            String publicKey,
            String notBefore,
            String notAfter) {

        public Block withPublicKey(String other) {
            return new Block(principal, subject, role, keyId, keyVersion, other, notBefore, notAfter);
        }

        public Block withValidity(String from, String until) {
            return new Block(principal, subject, role, keyId, keyVersion, publicKey, from, until);
        }

        public Block withNotAfter(String other) {
            return new Block(principal, subject, role, keyId, keyVersion, publicKey, notBefore, other);
        }
    }

    public static Block block(
            String principal, String subject, AuthorityRole role, String keyId, int keyVersion, Signer key) {
        return new Block(
                principal,
                subject,
                role.name(),
                keyId,
                Integer.toString(keyVersion),
                key.documentKey(),
                "2026-01-01T00:00:00Z",
                "2027-01-01T00:00:00Z");
    }

    public static byte[] document(int version, String previousDigest, List<Block> blocks) {
        return document(DEPLOYMENT, version, previousDigest, blocks, Optional.empty());
    }

    public static byte[] document(
            String deployment, int version, String previousDigest, List<Block> blocks, Optional<TrustRoots> nextRoots) {
        List<CanonicalStatement.Field> fields = new ArrayList<>();
        add(fields, "environment", ENVIRONMENT);
        add(fields, "deployment", deployment);
        add(fields, "version", Integer.toString(version));
        add(fields, "previous-digest", previousDigest);
        for (Block block : blocks) {
            add(fields, "principal", block.principal());
            add(fields, "subject", block.subject());
            add(fields, "role", block.role());
            add(fields, "key-id", block.keyId());
            add(fields, "key-version", block.keyVersion());
            add(fields, "public-key", block.publicKey());
            add(fields, "not-before", block.notBefore());
            add(fields, "not-after", block.notAfter());
        }
        nextRoots.ifPresent(roots -> {
            add(fields, "next-technical-root", roots.technical());
            add(fields, "next-financial-root", roots.financial());
        });
        return new CanonicalStatement(TrustDocument.TYPE, fields).bytes();
    }

    private static void add(List<CanonicalStatement.Field> fields, String name, String value) {
        fields.add(new CanonicalStatement.Field(name, value));
    }

    public static SignedTrustDocument signed(byte[] document, Signer technicalRoot, Signer financialRoot) {
        byte[] bytes = Arrays.copyOf(document, document.length);
        return new SignedTrustDocument(
                Base64.getEncoder().encodeToString(bytes),
                technicalRoot.publicKey(),
                technicalRoot.sign(bytes),
                financialRoot.publicKey(),
                financialRoot.sign(bytes));
    }
}
