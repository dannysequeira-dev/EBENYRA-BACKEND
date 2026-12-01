package com.ebenyra.platform.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Keys are generated for each run; no private key is stored anywhere. */
class SignedStatementTest {

    private static final List<String> NAMES = List.of("environment", "epoch", "evidence-digest");

    private static CanonicalStatement statement() {
        return new CanonicalStatement(
                "ebenyra-test/1",
                List.of(
                        new CanonicalStatement.Field("environment", "sandbox"),
                        new CanonicalStatement.Field("epoch", "3"),
                        new CanonicalStatement.Field("evidence-digest", "a".repeat(64))));
    }

    private static KeyPair keys() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static String encoded(KeyPair keys) {
        return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
    }

    private static String sign(PrivateKey key, byte[] bytes) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(bytes);
        return Base64.getEncoder().encodeToString(signer.sign());
    }

    private static void assertMalformed(String text) {
        assertThatThrownBy(
                        () -> CanonicalStatement.parse(text.getBytes(StandardCharsets.UTF_8), "ebenyra-test/1", NAMES))
                .as(text)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("MALFORMED_STATEMENT"));
    }

    @Test
    void readingTheRenderedBytesGivesTheSameStatement() {
        assertThat(CanonicalStatement.parse(statement().bytes(), "ebenyra-test/1", NAMES))
                .isEqualTo(statement());
    }

    @Test
    void anyOtherEncodingIsRefused() {
        String canonical = new String(statement().bytes(), StandardCharsets.UTF_8);

        assertMalformed(canonical.stripTrailing());
        assertMalformed(canonical + "\n");
        assertMalformed(canonical + "extra=1\n");
        assertMalformed(canonical.replace("\n", "\r\n"));
        assertMalformed(canonical.replace("ebenyra-test/1", "ebenyra-test/2"));
        assertMalformed(canonical.replace("epoch=3\n", ""));
        assertMalformed(canonical.replace("environment=sandbox\nepoch=3", "epoch=3\nenvironment=sandbox"));
        assertMalformed(canonical.replace("epoch=3", "epoch=3 "));
        assertMalformed(canonical.replace("epoch=3", "epoch="));
        assertMalformed(canonical.replace("epoch=3", "environment=3"));
    }

    @Test
    void aValueCannotSmuggleAnotherLine() {
        assertThatThrownBy(() -> new CanonicalStatement(
                        "ebenyra-test/1", List.of(new CanonicalStatement.Field("environment", "a\nepoch=9"))))
                .isInstanceOf(Problem.class);
    }

    @Test
    void aSignatureCoversEveryByteAndOnlyItsOwnKey() throws GeneralSecurityException {
        KeyPair signer = keys();
        byte[] bytes = statement().bytes();
        String signature = sign(signer.getPrivate(), bytes);
        byte[] tampered = bytes.clone();
        tampered[bytes.length - 2] ^= 1;

        assertThat(SignedStatements.verifies(bytes, signature, encoded(signer))).isTrue();
        assertThat(SignedStatements.verifies(tampered, signature, encoded(signer)))
                .isFalse();
        assertThat(SignedStatements.verifies(bytes, signature, encoded(keys()))).isFalse();
        assertThat(SignedStatements.verifies(bytes, signature.replace("=", ""), encoded(signer)))
                .as("the same signature written another way")
                .isFalse();
        assertThat(SignedStatements.verifies(bytes, "not base64!", encoded(signer)))
                .isFalse();
        assertThat(SignedStatements.verifies(bytes, Base64.getEncoder().encodeToString(new byte[64]), encoded(signer)))
                .isFalse();
    }

    @Test
    void onlyAnEd25519PublicKeyIsAcceptedAndItsDigestIdentifiesIt() throws GeneralSecurityException {
        KeyPair signer = keys();
        String rsa = Base64.getEncoder()
                .encodeToString(KeyPairGenerator.getInstance("RSA")
                        .generateKeyPair()
                        .getPublic()
                        .getEncoded());

        for (String wrong : List.of(rsa, "AAAA", "%%%")) {
            assertThatThrownBy(() -> SignedStatements.keyDigest(wrong)).isInstanceOf(Problem.class);
        }
        assertThat(SignedStatements.keyDigest(encoded(signer)))
                .isEqualTo(SignedStatements.keyDigest(encoded(signer)))
                .isNotEqualTo(SignedStatements.keyDigest(encoded(keys())));
    }
}
