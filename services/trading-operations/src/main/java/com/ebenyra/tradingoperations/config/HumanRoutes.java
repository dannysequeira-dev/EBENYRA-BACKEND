package com.ebenyra.tradingoperations.config;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The routes that a person may use, through a delegating caller (ADR-030, F012-01). A route that is not listed is
 * refused to such a caller: the ticker feed stays a route of workloads.
 */
public final class HumanRoutes {

    private static final String BASE = "/internal/v1/trading";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,100}");

    private HumanRoutes() {}

    public static List<DelegatedRoute> all() {
        List<DelegatedRoute> routes = new ArrayList<>();
        for (String read : List.of(
                "/suspensions",
                "/instructions/{id}",
                "/main-lines",
                "/history",
                "/locks",
                "/follow-rules",
                "/derivative-families",
                "/line-profiles",
                "/standing-work")) {
            routes.add(DelegatedRoute.read("GET", BASE + read));
        }
        routes.add(DelegatedRoute.mutate(
                "POST", BASE + "/instructions", "s13.instruction.create", HumanRoutes::idempotencyKey));
        for (var change : List.of(
                List.of("/suspensions", "s13.suspension.set"),
                List.of("/locks", "s13.lock.set"),
                List.of("/follow-rules", "s13.follow-rule.set"),
                List.of("/derivative-families", "s13.family.set"),
                List.of("/line-profiles", "s13.line-profile.set"),
                List.of("/responsibilities", "s13.responsibility.take"))) {
            String resource = BASE + change.get(0);
            routes.add(DelegatedRoute.mutate(
                    "POST", resource, change.get(1), (body, query) -> derivedKey(resource, body)));
        }
        return routes;
    }

    /** As the gateway derives it for a route without a key (design-closure, C5 clarification 2). */
    static String derivedKey(String resource, byte[] body) {
        JsonNode json = JSON.readTree(body);
        return RequestBinding.derivedKey(
                json.path("tenantId").asString(""),
                json.path("bookId").asString(""),
                resource,
                json.path("expectedVersion").asString(""),
                Digests.sha256Hex(body));
    }

    /** Anything without a well-formed key has no binding and is refused before a use case. */
    static String idempotencyKey(byte[] body, String query) {
        JsonNode key = JSON.readTree(body).path("idempotencyKey");
        if (!key.isString() || !KEY.matcher(key.asString()).matches()) {
            throw new IllegalArgumentException("No idempotency key");
        }
        return key.asString();
    }
}
