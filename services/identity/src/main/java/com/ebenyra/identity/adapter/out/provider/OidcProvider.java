package com.ebenyra.identity.adapter.out.provider;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.IdentityProvider;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The authorization code flow with PKCE S256 through the client and JOSE parts of Spring Security. The metadata is read
 * on first use, so that S02 starts without the provider. Identity tokens are accepted with RS256 only, and only when
 * issuer, audience, authorized party, times and nonce are right. Any doubt refuses.
 */
public final class OidcProvider implements IdentityProvider {

    private static final Logger LOG = LoggerFactory.getLogger(OidcProvider.class);
    private static final Set<String> CLIENT_ERRORS = Set.of("invalid_grant", "invalid_request", "invalid_client");

    public record Client(String id, String secret) {}

    private record Metadata(String authorization, String token, String keys) {}

    private final String issuer;
    private final Map<String, Client> clients;
    private final JdkClientHttpRequestFactory http;
    private final Map<UUID, NimbusJwtDecoder> decoders = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Metadata metadata;

    public OidcProvider(String issuer, Map<String, Client> clients) {
        this.issuer = issuer;
        this.clients = Map.copyOf(clients);
        this.http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        this.http.setReadTimeout(Duration.ofSeconds(3));
    }

    @Override
    public String authorizationUrl(UUID tenantId, Request request) {
        ClientRegistration registration = registration(tenantId, request.redirectUri());
        return authorization(registration, request).getAuthorizationRequestUri();
    }

    @Override
    public Claims redeem(UUID tenantId, Request request, String code) {
        ClientRegistration registration = registration(tenantId, request.redirectUri());
        var client = new RestClientAuthorizationCodeTokenResponseClient();
        client.setRestClient(RestClient.builder()
                .requestFactory(http)
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(
                        new org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler())
                .build());
        var response = OAuth2AuthorizationResponse.success(code)
                .redirectUri(request.redirectUri())
                .state(request.state())
                .build();
        Object idToken;
        try {
            idToken = client.getTokenResponse(new OAuth2AuthorizationCodeGrantRequest(
                            registration,
                            new OAuth2AuthorizationExchange(authorization(registration, request), response)))
                    .getAdditionalParameters()
                    .get("id_token");
        } catch (OAuth2AuthorizationException failed) {
            if (CLIENT_ERRORS.contains(failed.getError().getErrorCode())) {
                throw refused();
            }
            throw unavailable(failed);
        }
        if (!(idToken instanceof String token)) {
            throw refused();
        }
        Jwt jwt;
        try {
            jwt = decoder(tenantId, registration).decode(token);
        } catch (BadJwtException invalid) {
            throw refused();
        } catch (JwtException keysUnavailable) {
            throw unavailable(keysUnavailable);
        }
        if (!Objects.equals(jwt.getClaimAsString("nonce"), request.nonce())) {
            throw refused();
        }
        return new Claims(
                issuer,
                jwt.getSubject(),
                jwt.getClaimAsString("email"),
                Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")),
                jwt.getClaimAsInstant("auth_time"));
    }

    private NimbusJwtDecoder decoder(UUID tenantId, ClientRegistration registration) {
        return decoders.computeIfAbsent(tenantId, id -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(
                            registration.getProviderDetails().getJwkSetUri())
                    .jwsAlgorithm(SignatureAlgorithm.RS256)
                    .restOperations(new RestTemplate(http))
                    .build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    new JwtTimestampValidator(), new OidcIdTokenValidator(registration)));
            return decoder;
        });
    }

    private static OAuth2AuthorizationRequest authorization(ClientRegistration registration, Request request) {
        return OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId(registration.getClientId())
                .redirectUri(request.redirectUri())
                .scopes(registration.getScopes())
                .state(request.state())
                .attributes(values -> values.put(PkceParameterNames.CODE_VERIFIER, request.verifier()))
                .additionalParameters(values -> {
                    values.put("nonce", request.nonce());
                    // A provider that honours it has to state auth_time, which alone proves a recent authentication.
                    values.put("max_age", "300");
                    values.put(PkceParameterNames.CODE_CHALLENGE, challenge(request.verifier()));
                    values.put(PkceParameterNames.CODE_CHALLENGE_METHOD, "S256");
                })
                .build();
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(
                            MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private ClientRegistration registration(UUID tenantId, String redirectUri) {
        Client client = clients.get(tenantId.toString());
        if (issuer == null || issuer.isBlank() || client == null) {
            throw unavailable(null);
        }
        Metadata found = metadata();
        return ClientRegistration.withRegistrationId(tenantId.toString())
                .clientId(client.id())
                .clientSecret(client.secret())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(redirectUri)
                .scope("openid", "email")
                .authorizationUri(found.authorization())
                .tokenUri(found.token())
                .jwkSetUri(found.keys())
                .issuerUri(issuer)
                .userNameAttributeName("sub")
                .build();
    }

    private Metadata metadata() {
        Metadata known = metadata;
        if (known != null) {
            return known;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        try {
            JsonNode document = RestClient.builder()
                    .requestFactory(http)
                    .build()
                    .get()
                    .uri(issuer + "/.well-known/openid-configuration")
                    .retrieve()
                    .body(JsonNode.class);
            if (document == null || !issuer.equals(document.path("issuer").asString(""))) {
                throw unavailable(null);
            }
            Metadata read = new Metadata(
                    document.path("authorization_endpoint").asString(""),
                    document.path("token_endpoint").asString(""),
                    document.path("jwks_uri").asString(""));
            // No endpoint may be weaker than the issuer.
            String scheme = issuer.substring(0, issuer.indexOf(':') + 1);
            if (!read.authorization().startsWith(scheme)
                    || !read.token().startsWith(scheme)
                    || !read.keys().startsWith(scheme)) {
                throw unavailable(null);
            }
            metadata = read;
            return read;
        } catch (org.springframework.web.client.RestClientException failed) {
            throw unavailable(failed);
        }
    }

    private static Problem refused() {
        return new Problem(ErrorKind.FORBIDDEN, "SIGN_IN_REFUSED", "Sign-in was refused", false);
    }

    private static Problem unavailable(Exception cause) {
        if (cause != null) {
            LOG.warn("The provider cannot be used: {}", cause.getClass().getSimpleName());
        }
        return new Problem(ErrorKind.UNAVAILABLE, "PROVIDER_UNAVAILABLE", "The provider cannot be reached", true);
    }
}
