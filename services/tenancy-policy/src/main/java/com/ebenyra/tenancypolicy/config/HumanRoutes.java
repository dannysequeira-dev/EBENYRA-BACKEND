package com.ebenyra.tenancypolicy.config;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The routes that a person may use, through a delegating caller (ADR-030, F012-01). A route that is not listed is
 * refused to such a caller; a test fails on a handler that is neither listed here nor a route of a workload. The
 * operation key of every change is the idempotency key of its body.
 */
public final class HumanRoutes {

    private static final String BASE = "/internal/v1/tenancy";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private HumanRoutes() {}

    public static List<DelegatedRoute> all() {
        List<DelegatedRoute> routes = new ArrayList<>();
        change(routes, "/tenants", "tenant.create");
        change(routes, "/tenants/{id}/state", "tenant.state");
        change(routes, "/operators", "operator.create");
        change(routes, "/operators/{id}/state", "operator.state");
        change(routes, "/capital-pools", "capital-pool.create");
        change(routes, "/books", "book.create");
        change(routes, "/books/{id}/brands", "brand.create");
        change(routes, "/books/{id}/operator", "book.operator");
        change(routes, "/books/{id}/jurisdiction", "book.jurisdiction");
        change(routes, "/books/{id}/products", "book.products");
        change(routes, "/books/{id}/realm", "book.realm");
        change(routes, "/books/{id}/scope-rollouts", "book.rollout");
        change(routes, "/books/{id}/activation", "book.activate");
        change(routes, "/books/{id}/closure", "book.close");
        change(routes, "/books/{id}/suspension", "book.suspend");
        change(routes, "/policies/{bundle}/versions", "policy.version");
        change(routes, "/policies/{bundle}/versions/{number}/submission", "policy.submit");
        change(routes, "/policies/{bundle}/versions/{number}/withdrawal", "policy.withdraw");
        change(routes, "/domains", "domain.bind");
        change(routes, "/domains/{id}/proof", "domain.prove");
        change(routes, "/domains/{id}/release", "domain.release");
        change(routes, "/changes/{id}/decision", "change.decide");
        routes.add(DelegatedRoute.read("GET", BASE + "/policies/effective"));
        routes.add(DelegatedRoute.read("GET", BASE + "/changes/{id}"));
        return List.copyOf(routes);
    }

    private static void change(List<DelegatedRoute> routes, String path, String operation) {
        routes.add(DelegatedRoute.mutate("POST", BASE + path, "s01." + operation, HumanRoutes::idempotencyKey));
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
