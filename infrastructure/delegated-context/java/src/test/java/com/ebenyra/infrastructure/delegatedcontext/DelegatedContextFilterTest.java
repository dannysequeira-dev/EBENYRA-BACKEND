package com.ebenyra.infrastructure.delegatedcontext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The owner side after ServiceAuthFilter: who needs a context, on which route, and what the handler then sees. */
class DelegatedContextFilterTest {

    private static final String PATH = "/internal/v1/trading/instructions";
    private static final byte[] BODY = "{\"idempotencyKey\":\"key-1\"}".getBytes(StandardCharsets.UTF_8);

    private final Signing s02 = new Signing();
    private final DelegatedContextFilter filter = new DelegatedContextFilter(
            s02.verifier(),
            Map.of("api-gateway", new DelegatedContextProperties.Presenter(List.of("trading:read"))),
            List.of(
                    DelegatedRoute.read("GET", PATH + "/{id}"),
                    DelegatedRoute.mutate("POST", PATH, "s13.instruction.give", (body, query) -> "key-1")));

    private static MockHttpServletRequest request(String method, String path, String workload) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setAttribute(Caller.ATTRIBUTE, new Caller(workload, Set.of(), Set.of(), false));
        return request;
    }

    private MockFilterChain run(MockHttpServletRequest request, int status) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(chain.getRequest() == null).isEqualTo(status != 200);
        return chain;
    }

    private String bound(byte[] body) {
        DelegatedContext context =
                Signing.context(RequestBinding.of("s13.instruction.give", "key-1", "POST", PATH, null, body));
        Map<String, Object> claims = new java.util.LinkedHashMap<>(context.claims());
        claims.put("permissions", List.of("trading:read", "trading:instruct"));
        return s02.sign(claims);
    }

    @Test
    void givesTheHandlerTheWorkloadTheCutPermissionsTheScopeAndTheOriginator() throws Exception {
        MockHttpServletRequest request = request("POST", PATH, "api-gateway");
        request.setContent(BODY);
        request.addHeader(DelegatedContext.HEADER, bound(BODY));

        MockFilterChain chain = run(request, 200);

        Caller caller = (Caller) chain.getRequest().getAttribute(Caller.ATTRIBUTE);
        assertThat(caller.name()).isEqualTo("api-gateway");
        // trading:instruct is in the context and above the ceiling of the workload.
        assertThat(caller.permissions()).containsExactly("trading:read");
        assertThat(caller.scopes()).containsExactly(new Scope(Signing.TENANT, Signing.BOOK));
        assertThat(caller.allScopes()).isFalse();
        assertThat(chain.getRequest().getAttribute(Originator.ATTRIBUTE)).isInstanceOf(Originator.class);
        assertThat(chain.getRequest().getInputStream().readAllBytes()).isEqualTo(BODY);
    }

    @Test
    void refusesAnotherBodyThanTheOneSigned() throws Exception {
        MockHttpServletRequest request = request("POST", PATH, "api-gateway");
        request.setContent("{\"idempotencyKey\":\"key-1\",\"price\":\"2\"}".getBytes(StandardCharsets.UTF_8));
        request.addHeader(DelegatedContext.HEADER, bound(BODY));

        run(request, 401);
    }

    @Test
    void refusesNoContextTwoContextsAnUndeclaredRouteAndAContextFromAnotherCaller() throws Exception {
        String read = s02.sign(Signing.context(null).claims());
        run(request("GET", PATH + "/1", "api-gateway"), 401);

        MockHttpServletRequest twice = request("GET", PATH + "/1", "api-gateway");
        twice.addHeader(DelegatedContext.HEADER, read);
        twice.addHeader(DelegatedContext.HEADER, read);
        run(twice, 401);

        MockHttpServletRequest unlisted = request("GET", PATH + "/1%2F2", "api-gateway");
        unlisted.addHeader(DelegatedContext.HEADER, read);
        run(unlisted, 401);

        MockHttpServletRequest other = request("GET", PATH + "/1", "trading-operations");
        other.addHeader(DelegatedContext.HEADER, read);
        run(other, 401);

        MockHttpServletRequest plain = request("GET", PATH + "/1", "trading-operations");
        run(plain, 200);

        MockHttpServletRequest accepted = request("GET", PATH + "/1", "api-gateway");
        accepted.addHeader(DelegatedContext.HEADER, read);
        run(accepted, 200);
    }

    @Test
    void aDelegatingCallerHoldsNothingOfItsOwn() {
        DelegatedContextProperties properties = new DelegatedContextProperties(
                "trading-operations",
                1,
                URI.create("https://identity.synthetic.test/jwks"),
                "synthetic",
                Map.of("api-gateway", new DelegatedContextProperties.Presenter(List.of("trading:read"))));
        ServiceAuthProperties.Client own =
                new ServiceAuthProperties.Client("0".repeat(64), null, List.of("trading:read"), List.of(), false, null);

        assertThatThrownBy(() -> DelegatedContextAutoConfiguration.requireNoOwnAuthority(
                        properties, new ServiceAuthProperties(Map.of("api-gateway", own))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> DelegatedContextAutoConfiguration.requireNoOwnAuthority(
                        properties, new ServiceAuthProperties(Map.of())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theScopeIsComparedByItsKind() {
        ContextScope tenant = new ContextScope.Tenant(Signing.TENANT);

        tenant.requireTenant(Signing.TENANT);
        assertThatThrownBy(() -> tenant.requireBook(Signing.TENANT, Signing.BOOK))
                .hasMessageContaining("permission");
        assertThatThrownBy(tenant::requirePlatform).hasMessageContaining("permission");
        ContextScope book = new ContextScope.Book(Signing.TENANT, Signing.BOOK, null);
        book.requireBook(Signing.TENANT, Signing.BOOK);
        assertThatThrownBy(() -> book.requireTenant(Signing.TENANT)).hasMessageContaining("permission");
    }
}
