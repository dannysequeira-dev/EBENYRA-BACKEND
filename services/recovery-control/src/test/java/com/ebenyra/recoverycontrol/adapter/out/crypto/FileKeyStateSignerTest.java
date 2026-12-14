package com.ebenyra.recoverycontrol.adapter.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.SignedStatements;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The sandbox signer of the state key, with keys generated for each run. */
class FileKeyStateSignerTest {

    private static final byte[] STATEMENT = "synthetic statement".getBytes(StandardCharsets.UTF_8);

    @TempDir
    private Path directory;

    private static KeyPair keys(String algorithm) throws NoSuchAlgorithmException {
        return KeyPairGenerator.getInstance(algorithm).generateKeyPair();
    }

    private static String publicKey(KeyPair keys) {
        return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
    }

    private String file(String name, byte[] content) throws IOException {
        return Files.write(directory.resolve(name), content).toString();
    }

    @Test
    void signsWithAKeyThatTheEnvironmentSupplies() throws Exception {
        KeyPair keys = keys("Ed25519");
        byte[] der = keys.getPrivate().getEncoded();
        // The marker lines are assembled so that no file of the repository looks like a stored key.
        String marker = "PRIVATE " + "KEY-----";
        String pem =
                "-----BEGIN " + marker + "\n" + Base64.getEncoder().encodeToString(der) + "\n-----END " + marker + "\n";
        for (String path :
                new String[] {file("state.der", der), file("state.pem", pem.getBytes(StandardCharsets.US_ASCII))}) {
            FileKeyStateSigner signer = new FileKeyStateSigner("sandbox", path);
            assertThat(signer.available()).isTrue();
            assertThat(SignedStatements.verifies(STATEMENT, signer.sign(STATEMENT), publicKey(keys)))
                    .isTrue();
        }
    }

    @Test
    void refusesEveryEnvironmentButTheSandbox() throws Exception {
        String path = file("state.der", keys("Ed25519").getPrivate().getEncoded());
        for (String environment : new String[] {"production", "staging", "SANDBOX", "", null}) {
            assertThatThrownBy(() -> new FileKeyStateSigner(environment, path))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("only in the sandbox");
            assertThatThrownBy(() -> new FileKeyStateSigner(environment, "")).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void withoutAKeyItSignsNothing() {
        for (String path : new String[] {"", "  ", null}) {
            FileKeyStateSigner signer = new FileKeyStateSigner("sandbox", path);
            assertThat(signer.available()).isFalse();
            assertThatThrownBy(() -> signer.sign(STATEMENT))
                    .isInstanceOfSatisfying(
                            Problem.class,
                            problem -> assertThat(problem.code()).isEqualTo("RECOVERY_FENCE_UNAVAILABLE"));
        }
    }

    @Test
    void anUnusableKeyFileStopsTheStart() throws Exception {
        for (String path : new String[] {
            directory.resolve("absent").toString(),
            file("empty", new byte[0]),
            file("text", "not a key".getBytes(StandardCharsets.US_ASCII)),
            file("rsa.der", keys("RSA").getPrivate().getEncoded()),
            file("x25519.der", keys("X25519").getPrivate().getEncoded()),
            file("public.der", keys("Ed25519").getPublic().getEncoded()),
            file("large", new byte[5000])
        }) {
            assertThatThrownBy(() -> new FileKeyStateSigner("sandbox", path))
                    .as(path)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("no usable Ed25519");
        }
    }
}
