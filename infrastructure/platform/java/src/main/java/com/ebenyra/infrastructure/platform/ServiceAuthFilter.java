package com.ebenyra.infrastructure.platform;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.common.domain.valueobjects.Scope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates every business request with a bearer workload token and refuses to start without
 * configured callers. Transport security is required in front of any non-local deployment.
 */
public final class ServiceAuthFilter extends OncePerRequestFilter {

    private record Registered(byte[] digest, Caller caller, Instant expiresAt) {}

    private final List<Registered> registered = new ArrayList<>();
    private final Set<String> selfAuthenticated;

    public ServiceAuthFilter(ServiceAuthProperties properties) {
        this(properties, Set.of());
    }

    /** @param selfAuthenticated exact raw paths that the service authenticates itself */
    public ServiceAuthFilter(ServiceAuthProperties properties, Set<String> selfAuthenticated) {
        this.selfAuthenticated = Set.copyOf(selfAuthenticated);
        if (properties.callers().isEmpty() && this.selfAuthenticated.isEmpty()) {
            throw new IllegalStateException("No service callers configured; refusing to start");
        }
        Set<String> digests = new HashSet<>();
        properties.callers().forEach((name, client) -> {
            Caller caller = caller(name, client);
            register(digests, caller, client, client.tokenSha256());
            String next = client.nextTokenSha256();
            if (next != null && !next.isEmpty()) {
                register(digests, caller, client, next);
            }
        });
    }

    private void register(Set<String> digests, Caller caller, ServiceAuthProperties.Client client, String digest) {
        if (digest == null || !digest.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException("Caller " + caller.name() + " needs a lowercase SHA-256 token digest");
        }
        if (!digests.add(digest)) {
            throw new IllegalStateException("Callers must not share a credential");
        }
        registered.add(new Registered(HexFormat.of().parseHex(digest), caller, client.expiresAt()));
    }

    private static Caller caller(String name, ServiceAuthProperties.Client client) {
        if (client.allScopes() && !client.scopes().isEmpty()) {
            throw new IllegalStateException("Caller " + name + " must list scopes or use all-scopes, not both");
        }
        Set<Scope> scopes =
                client.scopes().stream().map(value -> parseScope(name, value)).collect(Collectors.toUnmodifiableSet());
        return new Caller(name, Set.copyOf(client.permissions()), scopes, client.allScopes());
    }

    private static Scope parseScope(String name, String value) {
        String[] parts = value.split("/", -1);
        if (parts.length != 2) {
            throw new IllegalStateException("Caller " + name + " scopes must be tenantId/bookId");
        }
        return new Scope(UUID.fromString(parts[0]), UUID.fromString(parts[1]));
    }

    /** The raw path as received, so that an encoded or decorated form of it is authenticated like anything else. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return selfAuthenticated.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Caller caller = authenticate(request.getHeader("Authorization"));
        if (caller == null) {
            reject(response);
            return;
        }
        request.setAttribute(Caller.ATTRIBUTE, caller);
        chain.doFilter(request, response);
    }

    private Caller authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        byte[] presented = Digests.sha256(header.substring("Bearer ".length()).getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        Caller match = null;
        // Every entry is compared so that timing does not reveal which caller matched.
        for (Registered candidate : registered) {
            if (MessageDigest.isEqual(candidate.digest(), presented)
                    && (candidate.expiresAt() == null || now.isBefore(candidate.expiresAt()))) {
                match = candidate.caller();
            }
        }
        return match;
    }

    private static void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType("application/json");
        String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
        // The correlation id is restricted to a safe alphabet by CorrelationFilter.
        response.getWriter()
                .write("{\"code\":\"UNAUTHENTICATED\",\"message\":\"Authentication is required\","
                        + "\"correlationId\":\"" + correlationId + "\",\"retryable\":false}");
    }
}
