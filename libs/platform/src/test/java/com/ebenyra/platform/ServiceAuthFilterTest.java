package com.ebenyra.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
        return new ServiceAuthProperties.Client(digest, permissions, List.of(TENANT + "/" + BOOK), false);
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
        assertThatThrownBy(() -> caller.require("wallet:write")).isInstanceOf(ApiException.class);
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
        assertThatThrownBy(() -> caller.scope(UUID.randomUUID(), BOOK)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> caller.scope(TENANT, UUID.randomUUID())).isInstanceOf(ApiException.class);
        Caller unscoped = new Caller("none", Set.of(), Set.of(), false);
        assertThatThrownBy(() -> unscoped.scope(TENANT, BOOK)).isInstanceOf(ApiException.class);
        ServiceAuthProperties.Client malformed =
                new ServiceAuthProperties.Client(digest("t"), List.of(), List.of(TENANT.toString()), false);
        assertThatThrownBy(() -> new ServiceAuthFilter(new ServiceAuthProperties(Map.of("bad", malformed))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void requestHashIsUnambiguous() {
        assertThat(RequestHash.of("ab", "c")).isNotEqualTo(RequestHash.of("a", "bc"));
        assertThat(RequestHash.of("a", null)).isNotEqualTo(RequestHash.of("a", "-"));
        assertThat(RequestHash.of("a", 1L)).isEqualTo(RequestHash.of("a", "1"));
    }
}
