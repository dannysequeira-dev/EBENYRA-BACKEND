package com.ebenyra.recoverycontrol.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The anchor of control head commitments (ADR-023). Off by default, and then a restore of the control plane's own
 * database is not detected by anything. Only the sandbox adapter exists: a file, with the public key that verifies every
 * commitment and a PKCS#8 key file that signs them. None of it is a production anchor.
 *
 * @param sandboxAcknowledged the operator states that the adapter is a sandbox stand-in and not an independent anchor
 * @param verifyEvery how often the anchor is read and compared with the local log
 * @param grace how long verifications may keep failing before opening leases are refused
 */
@ConfigurationProperties("ebenyra.recovery-control.anchor")
public record AnchorProperties(
        boolean enabled,
        String sandboxFile,
        String publicKey,
        String signingKeyFile,
        boolean sandboxAcknowledged,
        Duration verifyEvery,
        Duration grace) {

    public AnchorProperties {
        verifyEvery = verifyEvery == null ? Duration.ofSeconds(5) : verifyEvery;
        grace = grace == null ? Duration.ofSeconds(60) : grace;
        if (enabled && (blank(sandboxFile) || blank(publicKey) || blank(signingKeyFile))) {
            throw new IllegalStateException(
                    "An anchor that is on needs its file, its public key and its signing key file: nothing is assumed");
        }
        if (enabled && !sandboxAcknowledged) {
            throw new IllegalStateException(
                    "The only anchor is a sandbox file, which is no independent anchor: acknowledge it with sandbox-acknowledged=true");
        }
        if (verifyEvery.compareTo(Duration.ofMillis(100)) < 0 || grace.compareTo(verifyEvery) < 0) {
            throw new IllegalStateException("The grace of the anchor is at least its verification interval");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
