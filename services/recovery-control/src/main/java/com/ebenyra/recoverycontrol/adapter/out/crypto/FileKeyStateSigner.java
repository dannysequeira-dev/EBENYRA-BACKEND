package com.ebenyra.recoverycontrol.adapter.out.crypto;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.recoverycontrol.application.port.StateSigner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * <strong>Sandbox and tests only.</strong> Reads the Ed25519 state key from a PKCS#8 file, DER or
 * PEM, that the environment creates when it starts, such as a temporary secret. The key then lives in
 * the memory of this process. This is not custody of a production key, and the constructor refuses
 * every environment but the sandbox. No key is ever generated, stored or shipped by this code.
 *
 * <p>With no file configured there is no key, and no lease can be given.
 */
public final class FileKeyStateSigner implements StateSigner {

    private static final String ALGORITHM = "Ed25519";

    private static final int MAX_BYTES = 4096;

    /** Of the first byte of a DER sequence, which no PEM text starts with. */
    private static final byte DER_SEQUENCE = 0x30;

    private final Optional<PrivateKey> key;

    /** @param keyFile the path of the key file, or empty for no key */
    public FileKeyStateSigner(String environment, String keyFile) {
        if (!"sandbox".equals(environment)) {
            throw new IllegalStateException("A state key from a file is allowed only in the sandbox");
        }
        this.key = keyFile == null || keyFile.isBlank() ? Optional.empty() : Optional.of(read(Path.of(keyFile)));
    }

    private static PrivateKey read(Path file) {
        byte[] content = new byte[0];
        byte[] der = new byte[0];
        try {
            content = Files.readAllBytes(file);
            if (content.length == 0 || content.length > MAX_BYTES) {
                throw unusable(null);
            }
            der = content[0] == DER_SEQUENCE ? content.clone() : fromPem(content);
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
            throw unusable(e);
        } finally {
            Arrays.fill(content, (byte) 0);
            Arrays.fill(der, (byte) 0);
        }
    }

    private static byte[] fromPem(byte[] content) {
        String base64 = new String(content, StandardCharsets.US_ASCII)
                .lines()
                .filter(line -> !line.startsWith("-----"))
                .map(String::strip)
                .collect(Collectors.joining());
        return Base64.getDecoder().decode(base64);
    }

    /** The cause may describe the content of the file, so only its type is kept. */
    private static IllegalStateException unusable(Exception cause) {
        return new IllegalStateException("The state key file holds no usable Ed25519 PKCS#8 key"
                + (cause == null ? "" : " (" + cause.getClass().getSimpleName() + ")"));
    }

    @Override
    public boolean available() {
        return key.isPresent();
    }

    @Override
    public String sign(byte[] statement) {
        PrivateKey signing = key.orElseThrow(FileKeyStateSigner::unavailable);
        try {
            Signature signature = Signature.getInstance(ALGORITHM);
            signature.initSign(signing);
            signature.update(statement);
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw unavailable();
        }
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "RECOVERY_FENCE_UNAVAILABLE", "The state could not be signed", true);
    }
}
