package com.ebenyra.identity.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param securityEpochFloor the lowest stored security epoch with which the service opens (ADR-032)
 * @param tenancyUrl S01; empty denies every book
 * @param mailUrl the mail service; empty refuses registration and recovery
 * @param termsVersion stored with an acceptance while no book policy states one
 */
@ConfigurationProperties("ebenyra.identity")
public record IdentityProperties(
        long securityEpochFloor,
        Argon2 argon2,
        String tenancyUrl,
        String tenancyToken,
        Duration directoryMaxAge,
        String mailUrl,
        String mailToken,
        String termsVersion,
        Duration minimumResponse,
        String attemptSecret,
        Map<Integer, String> factorKeys,
        int factorKeyVersion,
        Google google,
        Limit limits,
        Webauthn webauthn,
        String environment,
        String deployment) {

    /** @param rpId empty refuses every passkey */
    public record Webauthn(String rpId, List<String> origins) {
        public Webauthn {
            origins = origins == null
                    ? List.of()
                    : origins.stream().filter(origin -> !origin.isBlank()).toList();
        }

        @Override
        public List<String> origins() {
            return List.copyOf(origins);
        }
    }

    /** @param clients one client for each tenant, by its identifier (D012-21) */
    public record Google(String issuer, String redirectTemplate, Map<String, Client> clients) {
        public Google {
            clients = clients == null ? Map.of() : Map.copyOf(clients);
        }
    }

    public record Client(String id, String secret) {}

    public record Limit(int sourceFailures, int aggregateFailures, int realmFailures, int realmRequests) {}

    public record Argon2(
            int memoryKib, int iterations, int parallelism, int permits, int staffReserved, Duration maxWait) {}

    public IdentityProperties {
        if (securityEpochFloor < 1) {
            throw new IllegalStateException("ebenyra.identity.security-epoch-floor must be at least 1");
        }
        if (argon2 == null || termsVersion == null || termsVersion.isBlank()) {
            throw new IllegalStateException("ebenyra.identity needs argon2 parameters and a terms version");
        }
        if (directoryMaxAge == null || directoryMaxAge.compareTo(Duration.ofSeconds(5)) > 0) {
            throw new IllegalStateException("ebenyra.identity.directory-max-age is at most 5s");
        }
        if (minimumResponse == null || minimumResponse.isNegative() || limits == null || google == null) {
            throw new IllegalStateException("ebenyra.identity needs a minimum response time, limits and google");
        }
        factorKeys = factorKeys == null ? Map.of() : Map.copyOf(factorKeys);
        webauthn = webauthn == null ? new Webauthn("", List.of()) : webauthn;
        environment = environment == null ? "" : environment;
        deployment = deployment == null ? "" : deployment;
        if (!insecureOrHttps(tenancyUrl) || !insecureOrHttps(mailUrl) || !insecureOrHttps(google.issuer())) {
            throw new IllegalStateException("Addresses of other services must be http or https");
        }
    }

    private static boolean insecureOrHttps(String url) {
        return url == null || url.isBlank() || url.startsWith("https://") || url.startsWith("http://");
    }

    /** Plain HTTP carries credentials, so only an isolated sandbox may use it. */
    boolean usesPlainHttp() {
        return (tenancyUrl != null && tenancyUrl.startsWith("http://"))
                || (mailUrl != null && mailUrl.startsWith("http://"))
                || (google.issuer() != null && google.issuer().startsWith("http://"));
    }
}
