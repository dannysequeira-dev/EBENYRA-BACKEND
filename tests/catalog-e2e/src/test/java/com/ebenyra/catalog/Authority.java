package com.ebenyra.catalog;

import com.ebenyra.infrastructure.delegatedcontext.ContextScope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Synthetic S02 and S01: the keys of contexts and the fence of one book, as the test states it. */
final class Authority implements AutoCloseable {

    /** What S01 states now; version 0 is an owner that does not answer. */
    record Stated(long version, boolean open) {}

    volatile Stated fence = new Stated(0, false);
    /** What S02 answers about standing authority; null is an S02 that does not answer. */
    volatile String standing = "AUTHORIZED";

    private final ECKey key;
    private final HttpServer server;
    private final UUID tenant;
    private final UUID book;

    Authority(UUID tenant, UUID book) {
        this.tenant = tenant;
        this.book = book;
        try {
            key = new ECKeyGenerator(Curve.P_256).keyID("k1").generate();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (JOSEException | IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Stated stated = fence;
            String answer = null;
            if (path.endsWith("/jwks")) {
                answer = CatalogStack.JSON.writeValueAsString(Map.of(
                        "epoch", 1,
                        "time", Instant.now().toEpochMilli(),
                        "keys", List.of(key.toPublicJWK().toJSONObject())));
            } else if (path.endsWith("/standing-authority") && standing != null) {
                answer = CatalogStack.JSON.writeValueAsString(Map.of("status", standing));
            } else if (path.endsWith("/tenancy/fences") && stated.version() > 0) {
                answer = CatalogStack.JSON.writeValueAsString(Map.of(
                        "securityEpoch",
                        1,
                        "fences",
                        List.of(Map.of(
                                "tenantId",
                                tenant,
                                "bookId",
                                book,
                                "version",
                                stated.version(),
                                "state",
                                stated.open() ? "OPEN" : "BLOCKED"))));
            }
            byte[] sent = (answer == null ? "{}" : answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer == null ? 503 : 200, sent.length);
            exchange.getResponseBody().write(sent);
            exchange.close();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The arguments that make a service read its keys from here. */
    String[] keys() {
        return new String[] {"--EBENYRA_IDENTITY_URL=" + url(), "--EBENYRA_IDENTITY_TOKEN=synthetic-jwks-token"};
    }

    /** A context as S02 signs it for the gateway; a binding makes it a change. */
    String context(
            String audience,
            DelegatedContext.PrincipalKind kind,
            String subject,
            Set<String> permissions,
            RequestBinding binding) {
        boolean anonymous = kind == DelegatedContext.PrincipalKind.ANONYMOUS;
        long now = Instant.now().getEpochSecond();
        var context = new DelegatedContext(
                audience,
                "api-gateway",
                kind,
                subject,
                anonymous ? null : UUID.randomUUID(),
                binding == null ? DelegatedContext.AccessClass.READ : DelegatedContext.AccessClass.MUTATE,
                permissions,
                new ContextScope.Book(tenant, book, null),
                null,
                anonymous ? null : "L2",
                anonymous ? null : now - 60,
                UUID.randomUUID(),
                4,
                1,
                now,
                now + (binding == null ? 30 : 10),
                UUID.randomUUID(),
                binding);
        var object = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.ES256)
                        .type(new JOSEObjectType(DelegatedContext.TYPE))
                        .keyID("k1")
                        .build(),
                new Payload(context.claims()));
        try {
            object.sign(new ECDSASigner(key));
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
        return object.serialize();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
