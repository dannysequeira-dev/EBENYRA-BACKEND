package com.ebenyra.infrastructure.recoveryadmission;

import com.ebenyra.common.recoverytrust.ReopeningVerifier;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What a service is configured to trust about its recovery state. All of it comes from deployment
 * configuration, never from a database that a restore could bring back.
 *
 * @param service the name of this service in leases, as the control plane knows it
 * @param controlUrl base address of the control plane
 * @param token the credential of this service at the control plane
 * @param stateKey Base64 of the public state key
 * @param epochFloor the lowest epoch that this deployment accepts, raised at an incident
 * @param technicalRoots SHA-256 fingerprints of the accepted technical roots
 * @param financialRoots SHA-256 fingerprints of the accepted financial roots
 * @param minimumTrustVersion the oldest trust document whose approvals are accepted
 * @param allowLegacy accepts the state before the first recovery epoch; it is never accepted once the
 *     gate of the service or {@code epochFloor} shows an epoch from 1
 * @param maxLeaseTtl a lease is relied on for the shorter of this and the time that it states
 * @param interval how often a lease is requested
 * @param requestTimeout how long a request may take
 */
@ConfigurationProperties("ebenyra.fence")
public record FenceProperties(
        String environment,
        String deployment,
        String service,
        URI controlUrl,
        String token,
        String stateKey,
        long epochFloor,
        Set<String> technicalRoots,
        Set<String> financialRoots,
        long minimumTrustVersion,
        boolean allowLegacy,
        Duration maxLeaseTtl,
        Duration interval,
        Duration requestTimeout) {

    public FenceProperties {
        technicalRoots = technicalRoots == null ? Set.of() : Set.copyOf(technicalRoots);
        financialRoots = financialRoots == null ? Set.of() : Set.copyOf(financialRoots);
        minimumTrustVersion = minimumTrustVersion == 0 ? 1 : minimumTrustVersion;
        maxLeaseTtl = maxLeaseTtl == null ? Duration.ofSeconds(10) : maxLeaseTtl;
        interval = interval == null ? Duration.ofSeconds(5) : interval;
        requestTimeout = requestTimeout == null ? Duration.ofSeconds(2) : requestTimeout;
        if (epochFloor < 0) {
            throw new IllegalStateException("The epoch floor is not negative");
        }
    }

    /** The opening policy. It refuses to be built without roots, so a service cannot start open. */
    public ReopeningVerifier.Policy policy() {
        return new ReopeningVerifier.Policy(
                environment, deployment, technicalRoots, financialRoots, minimumTrustVersion);
    }
}
