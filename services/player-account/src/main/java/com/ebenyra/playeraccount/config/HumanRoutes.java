package com.ebenyra.playeraccount.config;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The routes that a person may use, through a delegating caller (ADR-030, F012-01). A route that is not listed is
 * refused to such a caller; a test fails on a handler that is neither listed here nor a route of a workload. The
 * operation key of every change is the idempotency key of its body. A literal segment is listed before a variable one.
 */
public final class HumanRoutes {

    private static final String BASE = "/internal/v1/player-accounts";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private HumanRoutes() {}

    public static List<DelegatedRoute> all() {
        List<DelegatedRoute> routes = new ArrayList<>();
        read(routes, "/me");
        read(routes, "/me/preferences");
        change(routes, "/me", "account.join");
        change(routes, "/me/preferences", "account.preferences");
        change(routes, "/me/protection", "account.protect");
        change(routes, "/me/closure", "account.close");
        read(routes, "");
        read(routes, "/protective-requests");
        read(routes, "/cases/{caseId}");
        read(routes, "/changes/{id}");
        read(routes, "/{id}");
        read(routes, "/{id}/other-accounts");
        change(routes, "/cases", "case.open");
        change(routes, "/cases/{caseId}/accounts/{accountId}/restriction", "case.restrict");
        change(routes, "/recovery-releases", "recovery.release");
        change(routes, "/{id}/reveal", "account.reveal");
        change(routes, "/{id}/profile", "account.profile");
        change(routes, "/{id}/restrictions", "account.restrict");
        change(routes, "/{id}/suspension", "account.suspend");
        change(routes, "/{id}/lifting", "account.lift");
        change(routes, "/{id}/reopening", "account.reopen");
        change(routes, "/{id}/closure", "account.staff-close");
        change(routes, "/{id}/agent", "account.agent");
        change(routes, "/lifting-changes/{id}/decision", "change.lifting");
        change(routes, "/reopening-changes/{id}/decision", "change.reopening");
        change(routes, "/closure-changes/{id}/decision", "change.closure");
        change(routes, "/agent-changes/{id}/decision", "change.agent");
        change(routes, "/recovery-release-changes/{id}/decision", "change.recovery-release");
        return List.copyOf(routes);
    }

    private static void read(List<DelegatedRoute> routes, String path) {
        routes.add(DelegatedRoute.read("GET", BASE + path));
    }

    private static void change(List<DelegatedRoute> routes, String path, String operation) {
        routes.add(DelegatedRoute.mutate("POST", BASE + path, "s03." + operation, HumanRoutes::idempotencyKey));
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
