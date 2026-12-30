package com.ebenyra.tenancypolicy.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param securityEpochFloor the lowest stored security epoch with which the service opens (ADR-032)
 * @param rolloutWorkloads the workloads that serve books and must be attested before an activation
 * @param reservedHostSuffixes platform names that no tenant may bind
 * @param maxBooksPerTenant the most books of one tenant
 * @param maxBooks the most books of the deployment, at most what one publication rewrites
 * @param syntheticProofSuffix sandbox only: hosts under it count as proven; empty verifies nothing
 */
@ConfigurationProperties("ebenyra.tenancy")
public record TenancyProperties(
        long securityEpochFloor,
        List<String> rolloutWorkloads,
        List<String> reservedHostSuffixes,
        String syntheticProofSuffix,
        int maxBooksPerTenant,
        int maxBooks) {

    public TenancyProperties {
        if (securityEpochFloor < 1) {
            throw new IllegalStateException("ebenyra.tenancy.security-epoch-floor must be at least 1");
        }
        if (rolloutWorkloads == null || rolloutWorkloads.isEmpty()) {
            throw new IllegalStateException("ebenyra.tenancy.rollout-workloads must name the serving workloads");
        }
        rolloutWorkloads = List.copyOf(rolloutWorkloads);
        reservedHostSuffixes = reservedHostSuffixes == null ? List.of() : List.copyOf(reservedHostSuffixes);
    }
}
