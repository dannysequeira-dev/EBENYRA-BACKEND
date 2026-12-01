package com.ebenyra.recoverycontrol.config;

import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Which environment and deployment this control plane serves, which roots it accepts and how it
 * leases.
 *
 * <p>Only {@code sandbox} starts. No production custody of keys has been selected or built, and this
 * refusal keeps the control plane out of any other environment until it is.
 *
 * @param technicalRootFingerprints SHA-256 of each accepted 32 byte root key; more than one only
 *     while a root is rotated
 * @param stateKeyFile sandbox only: the PKCS#8 file of the state key; empty means no lease is given
 * @param leaseTtl how long a service may rely on a lease, from the moment it asked
 * @param transactionTimeout the longest database transaction that the services allow
 */
@ConfigurationProperties("ebenyra.recovery-control")
public record RecoveryControlProperties(
        String environment,
        String deployment,
        List<String> technicalRootFingerprints,
        List<String> financialRootFingerprints,
        String stateKeyFile,
        Duration leaseTtl,
        Duration transactionTimeout) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._:+-]{1,128}");

    public RecoveryControlProperties {
        if (!"sandbox".equals(environment)) {
            throw new IllegalStateException("Only the sandbox environment may start: no production key custody exists");
        }
        if (deployment == null || !NAME.matcher(deployment).matches()) {
            throw new IllegalStateException("A deployment name is required");
        }
        technicalRootFingerprints =
                technicalRootFingerprints == null ? List.of() : List.copyOf(technicalRootFingerprints);
        financialRootFingerprints =
                financialRootFingerprints == null ? List.of() : List.copyOf(financialRootFingerprints);
    }
}
