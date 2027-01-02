package com.ebenyra.identitye2e;

import com.ebenyra.identity.adapter.out.crypto.Es256ContextSigner;
import com.ebenyra.identity.application.port.ContextSigner;
import com.ebenyra.identity.domain.ScopeKind;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.tenancypolicy.config.HumanRoutes;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * The people of the S01 tests. A person reaches S01 through the delegating caller with a signed context, as S02 would
 * sign it: for the scope of the request where the person holds it, and otherwise for a scope that the person holds,
 * because S02 signs no other. The signing key and the key set are stand-ins of S02.
 */
final class Persons {

    static final String GATEWAY = "synthetic-delegating-token";

    /** @param platform whether the person holds anything of platform scope */
    record Person(String name, Set<String> permissions, boolean platform, List<TenancyStack.Pair> pairs) {}

    private record Scope(ScopeKind kind, UUID tenant, UUID book) {}

    private static final Pattern BOOK = Pattern.compile("/books/([^/]+)/.*");
    private static final Pattern POLICY = Pattern.compile("/policies/([^/]+)/versions.*");
    private static final Pattern CHANGE = Pattern.compile("/changes/([^/?]+).*");

    private static final JWKSet KEYS = new JWKSet(List.of(key()));
    private static final ContextSigner SIGNER = new Es256ContextSigner(KEYS, "person");
    private static final HttpServer PUBLISHED = publish();

    private Persons() {}

    /** A context signed with the key that {@link #keySetUrl()} publishes. */
    static String sign(ContextSigner.Claims claims) {
        return SIGNER.sign(claims);
    }

    static String keySetUrl() {
        return "http://127.0.0.1:" + PUBLISHED.getAddress().getPort() + "/internal/v1/identity/jwks";
    }

    private static ECKey key() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("person").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer publish() {
        return IdentityStack.serve(exchange -> IdentityStack.reply(
                exchange,
                200,
                TenancyStack.JSON.writeValueAsString(Map.of(
                        "epoch",
                        1,
                        "time",
                        Instant.now().toEpochMilli(),
                        "keys",
                        List.of(KEYS.getKeys().getFirst().toPublicJWK().toJSONObject())))));
    }

    /** The context for exactly this request. An undeclared route gets a reading context, which is refused. */
    static String context(Person person, String method, URI address, byte[] body) {
        String path = address.getRawPath();
        DelegatedRoute route = HumanRoutes.all().stream()
                .filter(candidate -> matches(candidate, method, path))
                .findFirst()
                .orElse(null);
        RequestBinding binding = null;
        if (route != null && route.operation() != null) {
            binding = RequestBinding.of(
                    route.operation(),
                    route.operationKey().apply(body, address.getRawQuery()),
                    method,
                    path,
                    address.getRawQuery(),
                    body);
        }
        Scope scope = scope(person, path.substring(TenancyStack.API.length()), address.getRawQuery(), body);
        long now = Instant.now().getEpochSecond();
        return SIGNER.sign(new ContextSigner.Claims(
                "tenancy-policy",
                "api-gateway",
                "STAFF",
                person.name(),
                UUID.randomUUID(),
                binding == null ? "READ" : "MUTATE",
                person.permissions(),
                scope.kind(),
                scope.tenant(),
                scope.book(),
                null,
                "L2",
                now,
                UUID.randomUUID(),
                1,
                1,
                now,
                now + 5,
                UUID.randomUUID(),
                binding == null ? null : binding.operation(),
                binding == null ? null : binding.operationKey(),
                binding == null ? null : binding.requestHash()));
    }

    /** The declared route of a request; the filter of the service decides this for itself. */
    static boolean matches(DelegatedRoute route, String method, String path) {
        return route.method().equals(method) && path.matches(route.path().replaceAll("\\{[a-z]+}", "[A-Za-z0-9_:-]+"));
    }

    private static Scope scope(Person person, String path, String query, byte[] body) {
        Scope wanted = wanted(path, query, body);
        if (wanted.kind() == ScopeKind.PLATFORM) {
            if (person.platform()) {
                return wanted;
            }
            wanted = new Scope(ScopeKind.BOOK, null, null);
        }
        UUID tenant = wanted.tenant();
        UUID book = wanted.book();
        boolean held = person.pairs().stream()
                .anyMatch(pair -> pair.tenant().equals(tenant)
                        && (book == null || pair.book().equals(book)));
        if (held) {
            return wanted;
        }
        TenancyStack.Pair own = person.pairs().getFirst();
        return new Scope(wanted.kind(), own.tenant(), wanted.kind() == ScopeKind.BOOK ? own.book() : null);
    }

    private static Scope wanted(String path, String query, byte[] body) {
        JsonNode json = body.length == 0 ? null : TenancyStack.JSON.readTree(body);
        UUID tenant = json == null ? null : id(json.path("tenantId").asString(""));
        if (path.startsWith("/tenants")) {
            return new Scope(ScopeKind.PLATFORM, null, null);
        }
        Matcher change = CHANGE.matcher(path);
        if (change.matches()) {
            return ofChange(id(change.group(1)));
        }
        Matcher book = BOOK.matcher(path);
        if (book.matches() && !path.endsWith("/operator")) {
            return new Scope(ScopeKind.BOOK, tenant, id(book.group(1)));
        }
        Matcher policy = POLICY.matcher(path);
        if (policy.matches()) {
            String[] bundle = policy.group(1).split(":", 2);
            return switch (bundle[0]) {
                case "PLATFORM", "JURISDICTION" -> new Scope(ScopeKind.PLATFORM, null, null);
                case "BOOK" -> new Scope(ScopeKind.BOOK, tenant, id(bundle[1]));
                case "BRAND" -> new Scope(ScopeKind.BOOK, tenant, brandBook(id(bundle[1])));
                default -> new Scope(ScopeKind.TENANT, tenant, null);
            };
        }
        if (path.startsWith("/policies/effective")) {
            return new Scope(ScopeKind.BOOK, parameter(query, "tenantId"), parameter(query, "bookId"));
        }
        return new Scope(ScopeKind.TENANT, tenant, null);
    }

    private static Scope ofChange(UUID id) {
        String row = id == null
                ? null
                : TenancyStack.value(
                        "SELECT coalesce(tenant_id::text, '') || '|' || coalesce(book_id::text, '') || '|' || action "
                                + "FROM change_request WHERE id = ?",
                        id);
        if (row == null) {
            return new Scope(ScopeKind.TENANT, null, null);
        }
        String[] of = row.split("\\|", -1);
        if (of[0].isEmpty() || of[2].startsWith("TENANT_")) {
            return new Scope(ScopeKind.PLATFORM, null, null);
        }
        return of[1].isEmpty() || "BOOK_OPERATOR".equals(of[2])
                ? new Scope(ScopeKind.TENANT, id(of[0]), null)
                : new Scope(ScopeKind.BOOK, id(of[0]), id(of[1]));
    }

    private static UUID brandBook(UUID brand) {
        String book = TenancyStack.value("SELECT book_id FROM brand WHERE id = ?", brand);
        return book == null ? null : UUID.fromString(book);
    }

    private static UUID parameter(String query, String name) {
        for (String part : (query == null ? "" : query).split("&")) {
            if (part.startsWith(name + "=")) {
                return id(part.substring(name.length() + 1));
            }
        }
        return null;
    }

    private static UUID id(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException none) {
            return null;
        }
    }
}
