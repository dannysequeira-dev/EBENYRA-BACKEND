package com.ebenyra.identity.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialRpEntity;
import org.springframework.security.web.webauthn.management.ImmutablePublicKeyCredentialCreationOptionsRequest;
import org.springframework.security.web.webauthn.management.MapPublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.MapUserCredentialRepository;
import org.springframework.security.web.webauthn.management.Webauthn4JRelyingPartyOperations;

/** T201: the chosen library parts work behind ports, and none of them installs a security filter chain. */
class LibrariesWithoutFilterChainTest {

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(
            excludeName = {
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
                "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
                "com.ebenyra.infrastructure.dataaccess.DataaccessAutoConfiguration"
            })
    static class Bare {}

    @Test
    void argon2JoseOidcClientAndPasskeyPartsWorkOnTheirOwn() throws Exception {
        Argon2PasswordEncoder argon = new Argon2PasswordEncoder(16, 32, 1, 19_456, 2);
        String hash = argon.encode("a synthetic pass phrase");
        assertThat(hash).startsWith("$argon2id$v=19$m=19456,t=2,p=1$");
        assertThat(argon.matches("a synthetic pass phrase", hash)).isTrue();
        assertThat(argon.matches("another phrase", hash)).isFalse();

        ECKey key = new ECKeyGenerator(Curve.P_256).keyID("t201").generate();
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
        String token = encoder.encode(JwtEncoderParameters.from(
                        JwsHeader.with(SignatureAlgorithm.ES256).build(),
                        JwtClaimsSet.builder()
                                .subject("s")
                                .expiresAt(Instant.now().plusSeconds(60))
                                .build()))
                .getTokenValue();
        var processor = new DefaultJWTProcessor<SecurityContext>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(
                JWSAlgorithm.ES256, new ImmutableJWKSet<>(new JWKSet(key.toPublicJWK()))));
        assertThat(new NimbusJwtDecoder(processor).decode(token).getSubject()).isEqualTo("s");

        assertThat(ClientRegistration.withRegistrationId("synthetic")
                        .clientId("client")
                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                        .redirectUri("https://brand.test/callback")
                        .authorizationUri("https://provider.test/authorize")
                        .tokenUri("https://provider.test/token")
                        .build()
                        .getClientId())
                .isEqualTo("client");

        var relyingParty = new Webauthn4JRelyingPartyOperations(
                new MapPublicKeyCredentialUserEntityRepository(),
                new MapUserCredentialRepository(),
                PublicKeyCredentialRpEntity.builder()
                        .id("staff.test")
                        .name("EBENYRA staff")
                        .build(),
                Set.of("https://staff.test"));
        var options = relyingParty.createPublicKeyCredentialCreationOptions(
                new ImmutablePublicKeyCredentialCreationOptionsRequest(new UsernamePasswordAuthenticationToken(
                        "staff@synthetic.test", null, AuthorityUtils.createAuthorityList("ROLE_STAFF"))));
        assertThat(options.getChallenge().getBytes()).hasSizeGreaterThanOrEqualTo(16);
    }

    @Test
    void noSecurityFilterChainExistsAndTheServiceFilterStillAnswers() throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Bare.class)
                .run(
                        "--server.port=0",
                        "--spring.config.name=t201",
                        "--ebenyra.transport.insecure-allowed=true",
                        "--ebenyra.auth.callers.probe.token-sha256=" + "0".repeat(64),
                        "--ebenyra.auth.callers.probe.all-scopes=true")) {
            assertThat(context.getBeanNamesForType(SecurityFilterChain.class)).isEmpty();
            assertThat(context.containsBean("springSecurityFilterChain")).isFalse();
            assertThat(context.containsBean("serviceAuthFilter")).isTrue();
            String port = context.getEnvironment().getProperty("local.server.port");
            HttpResponse<String> response = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/anything"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("UNAUTHENTICATED");
        }
    }
}
