package com.ebenyra.infrastructure.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ServiceAuthFilterTest {

    private static String digest(String token) {
        return HexFormat.of().formatHex(Digests.sha256(token.getBytes(StandardCharsets.UTF_8)));
    }

    private final ServiceAuthFilter filter = new ServiceAuthFilter(new ServiceAuthProperties(
            Map.of("transactions", client(digest("synthetic-token"), List.of("wallet:read")))));

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID BOOK = UUID.randomUUID();

    private static ServiceAuthProperties.Client client(String digest, List<String> permissions) {
        return new ServiceAuthProperties.Client(digest, null, permissions, List.of(TENANT + "/" + BOOK), false, null);
    }

    private static void assertForbidden(ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(Problem.class, p -> assertThat(p.kind()).isEqualTo(ErrorKind.FORBIDDEN));
    }

    private MockHttpServletResponse call(String authorization, MockHttpServletRequest request) throws Exception {
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void authenticatesAConfiguredCallerWithItsPermissionsOnly() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        assertThat(call("Bearer synthetic-token", request).getStatus()).isEqualTo(200);
        Caller caller = (Caller) request.getAttribute(Caller.ATTRIBUTE);
        assertThat(caller.name()).isEqualTo("transactions");
        caller.require("wallet:read");
        assertForbidden(() -> caller.require("wallet:write"));
    }

    @Test
    void rejectsMissingMalformedAndUnknownCredentials() throws Exception {
        for (String header : new String[] {null, "", "Bearer ", "Bearer wrong", "Basic synthetic-token"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
            assertThat(call(header, request).getStatus()).isEqualTo(401);
            assertThat(request.getAttribute(Caller.ATTRIBUTE)).isNull();
        }
    }

    @Test
    void onlyTheExactSelfAuthenticatedPathIsLetThrough() throws Exception {
        var open = new ServiceAuthFilter(new ServiceAuthProperties(Map.of()), java.util.Set.of("/v1/realtime"));
        for (String path : new String[] {"/v1/realtime/", "/v1/%72ealtime", "/V1/realtime", "/x"}) {
            var response = new MockHttpServletResponse();
            open.doFilter(new MockHttpServletRequest("GET", path), response, new MockFilterChain());
            assertThat(response.getStatus()).as(path).isEqualTo(401);
        }
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        open.doFilter(new MockHttpServletRequest("GET", "/v1/realtime"), response, chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void presentingTheStoredDigestDoesNotAuthenticate() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        assertThat(call("Bearer " + digest("synthetic-token"), request).getStatus())
                .isEqualTo(401);
    }

    @Test
    void refusesToStartWithoutUsableOrDistinctCredentials() {
        assertThatThrownBy(() -> new ServiceAuthFilter(new ServiceAuthProperties(Map.of())))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new ServiceAuthFilter(new ServiceAuthProperties(Map.of("a", client("", List.of())))))
                .isInstanceOf(IllegalStateException.class);
        ServiceAuthProperties.Client shared = client(digest("same"), List.of());
        assertThatThrownBy(() -> new ServiceAuthFilter(new ServiceAuthProperties(Map.of("a", shared, "b", shared))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aCredentialActsOnlyInItsConfiguredScopes() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
        call("Bearer synthetic-token", request);
        Caller caller = (Caller) request.getAttribute(Caller.ATTRIBUTE);

        assertThat(caller.scope(TENANT, BOOK)).isEqualTo(new Scope(TENANT, BOOK));
        assertForbidden(() -> caller.scope(UUID.randomUUID(), BOOK));
        assertForbidden(() -> caller.scope(TENANT, UUID.randomUUID()));
        Caller unscoped = new Caller("none", Set.of(), Set.of(), false);
        assertThatThrownBy(() -> unscoped.scope(TENANT, BOOK)).isInstanceOf(Problem.class);
        ServiceAuthProperties.Client malformed =
                new ServiceAuthProperties.Client(digest("t"), null, List.of(), List.of(TENANT.toString()), false, null);
        assertThatThrownBy(() -> new ServiceAuthFilter(new ServiceAuthProperties(Map.of("bad", malformed))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anExpiredCredentialIsRefusedAndRotationAcceptsBothDigests() throws Exception {
        ServiceAuthFilter rotating = new ServiceAuthFilter(new ServiceAuthProperties(Map.of(
                "rotating",
                new ServiceAuthProperties.Client(
                        digest("old"),
                        digest("new"),
                        List.of(),
                        List.of(),
                        false,
                        Instant.now().plusSeconds(60)),
                "expired",
                new ServiceAuthProperties.Client(
                        digest("stale"),
                        null,
                        List.of(),
                        List.of(),
                        false,
                        Instant.now().minusSeconds(1)))));
        for (Map.Entry<String, Integer> expected :
                Map.of("old", 200, "new", 200, "stale", 401).entrySet()) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");
            request.addHeader("Authorization", "Bearer " + expected.getKey());
            MockHttpServletResponse response = new MockHttpServletResponse();
            rotating.doFilter(request, response, new MockFilterChain());
            assertThat(response.getStatus()).as(expected.getKey()).isEqualTo(expected.getValue());
        }
    }

    @Test
    void sensitivePermissionsNeedExplicitScopesAndTwoPeople() {
        ServiceAuthProperties unscoped = new ServiceAuthProperties(Map.of(
                "a", new ServiceAuthProperties.Client(digest("a"), null, List.of("x:freeze"), List.of(), true, null)));
        assertThatThrownBy(() -> CallerPolicy.requireExplicitScopes(unscoped, Set.of("x:freeze")))
                .isInstanceOf(IllegalStateException.class);
        ServiceAuthProperties both =
                new ServiceAuthProperties(Map.of("a", client(digest("a"), List.of("x:request", "x:approve"))));
        assertThatThrownBy(() -> CallerPolicy.requireSeparation(both, "x:request", "x:approve"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void plainHttpIsRefusedUnlessExplicitlyAllowed() {
        MockEnvironment plain = new MockEnvironment();
        assertThatThrownBy(() -> new TransportPolicy(new TransportProperties(false, null), plain, null))
                .isInstanceOf(IllegalStateException.class);
        MockEnvironment disabled = new MockEnvironment()
                .withProperty("server.ssl.bundle", "b")
                .withProperty("server.ssl.enabled", "false");
        assertThatThrownBy(() -> new TransportPolicy(new TransportProperties(false, null), disabled, null))
                .isInstanceOf(IllegalStateException.class);
        TransportPolicy secure = new TransportPolicy(
                new TransportProperties(false, null),
                new MockEnvironment().withProperty("server.ssl.bundle", "b"),
                null);
        secure.requireSecureTarget(URI.create("https://wallet:8443"));
        assertThatThrownBy(() -> secure.requireSecureTarget(URI.create("http://wallet:8080")))
                .isInstanceOf(IllegalStateException.class);
        new TransportPolicy(new TransportProperties(true, null), plain, null)
                .requireSecureTarget(URI.create("http://wallet:8080"));
    }

    @Test
    void requestHashIsUnambiguous() {
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("a", "bc"));
        assertThat(RequestHash.of("a", null)).isNotEqualTo(RequestHash.of("a", "-"));
        assertThat(RequestHash.of("a", 1L)).isEqualTo(RequestHash.of("a", "1"));
    }

    /** Persisted idempotency hashes must keep matching. The digest was computed independently. */
    @Test
    void requestHashAlgorithmIsFrozen() {
        assertThat(RequestHash.of("hold", null, 10_000L))
                .isEqualTo("4c5a2176b0363d5986d074bd92c657e93e6f9774d060c78e2ae61234a4a5d865");
    }
}
