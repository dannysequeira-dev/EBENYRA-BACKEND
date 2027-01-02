package com.ebenyra.playeraccount.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param securityEpochFloor the lowest stored security epoch with which the service opens (ADR-032)
 * @param termsVersion the terms that a player accepts when joining; equal to what S02 was configured with
 * @param numberStart the first account number of a book
 * @param numberBlock how many numbers one book gets in one security epoch
 * @param revealsPerHour how many private fields one person may reveal in an hour
 * @param profileKeys base64 keys of 32 bytes by version, never in the repository for production
 * @param profileKeyVersion the version that seals new values
 */
@ConfigurationProperties("ebenyra.players")
public record PlayerAccountProperties(
        long securityEpochFloor,
        String termsVersion,
        long numberStart,
        long numberBlock,
        int revealsPerHour,
        Map<Integer, String> profileKeys,
        int profileKeyVersion) {

    public PlayerAccountProperties {
        if (securityEpochFloor < 1) {
            throw new IllegalStateException("ebenyra.players.security-epoch-floor must be at least 1");
        }
        if (termsVersion == null || termsVersion.isBlank()) {
            throw new IllegalStateException("ebenyra.players.terms-version is required");
        }
        if (numberStart < 1 || numberBlock < 1 || revealsPerHour < 1) {
            throw new IllegalStateException("The limits of ebenyra.players must be positive");
        }
        profileKeys = profileKeys == null ? Map.of() : Map.copyOf(profileKeys);
    }
}
