package com.ebenyra.common.recoverytrust;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    /** Everything before the 32 key bytes of an Ed25519 SubjectPublicKeyInfo (RFC 8410). */
    private static final String SPKI_PREFIX = "302a300506032b6570032100";

    private static String base64(String hex) {
        return Base64.getEncoder().encodeToString(HexFormat.of().parseHex(hex));
    }

    private static void assertRefusedKey(String key) {
        byte[] bytes = statement().bytes();
        String signature = Base64.getEncoder().encodeToString(new byte[64]);
        for (ThrowingCallable acceptance : List.<ThrowingCallable>of(
                () -> SignedStatements.keyDigest(key), () -> SignedStatements.verifies(bytes, signature, key))) {
            assertThatThrownBy(acceptance)
                    .as(key)
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_PUBLIC_KEY"));
        }
    }

    /**
     * The published encodings of the small-order points (Chalkias, Garillot and Nikolaenko, "Taming
     * the many EdDSAs"; the libsodium block list): the eight canonical ones, then the six others that
     * a lenient decoder reads as one of them.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "0100000000000000000000000000000000000000000000000000000000000000",
                "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
                "0000000000000000000000000000000000000000000000000000000000000000",
                "0000000000000000000000000000000000000000000000000000000000000080",
                "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
                "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85",
                "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
                "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa",
                "0100000000000000000000000000000000000000000000000000000000000080",
                "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
                "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
                "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
                "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
                "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
            })
    void aSmallOrderKeyIsRefusedInEveryEncoding(String point) {
        assertRefusedKey(base64(SPKI_PREFIX + point));
    }

    /** y = p + 3 and y = 2^255 - 1 are above the field prime, so they are second encodings. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "f0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
            })
    void aNonCanonicalCoordinateIsRefused(String point) {
        assertRefusedKey(base64(SPKI_PREFIX + point));
    }

    /** With the identity as key, R = identity and S = 0 satisfy the equation for any message. */
    @Test
    void aSignatureMadeWithoutAnyPrivateKeyIsNotAccepted() {
        String identity = "01" + "00".repeat(31);
        String forged = base64(identity + "00".repeat(32));

        assertThatThrownBy(() -> SignedStatements.verifies(statement().bytes(), forged, base64(SPKI_PREFIX + identity)))
                .isInstanceOf(Problem.class);
    }

    @Test
    void onlyExactlyAnEd25519SubjectPublicKeyInfoIsAccepted() throws GeneralSecurityException {
        String key = HexFormat.of().formatHex(keys().getPublic().getEncoded());
        assertThat(key).startsWith(SPKI_PREFIX);
        String raw = key.substring(SPKI_PREFIX.length());

        assertRefusedKey(base64(raw));
        assertRefusedKey(base64(key + "00"));
        assertRefusedKey(base64(key.substring(0, key.length() - 2)));
        // The same bytes under the identifiers of X25519 and Ed448.
        assertRefusedKey(base64("302a300506032b656e032100" + raw));
        assertRefusedKey(base64("302a300506032b6571032100" + raw));
        // Explicit NULL parameters, which RFC 8410 does not allow.
        assertRefusedKey(base64("302c300706032b65700500032100" + raw));
        for (String other : List.of("Ed448", "X25519")) {
            assertRefusedKey(Base64.getEncoder()
                    .encodeToString(KeyPairGenerator.getInstance(other)
                            .generateKeyPair()
                            .getPublic()
                            .getEncoded()));
        }
        // The same key written another way.
        assertRefusedKey(base64(key).replace("=", ""));
    }

    @Test
    void theDigestIsOfTheThirtyTwoKeyBytes() throws GeneralSecurityException {
        byte[] der = keys().getPublic().getEncoded();

        assertThat(SignedStatements.keyDigest(Base64.getEncoder().encodeToString(der)))
                .isEqualTo(
                        HexFormat.of().formatHex(Digests.sha256(Arrays.copyOfRange(der, der.length - 32, der.length))));
    }
}
