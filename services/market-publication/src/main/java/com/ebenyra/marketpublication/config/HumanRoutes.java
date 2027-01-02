package com.ebenyra.marketpublication.config;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedRoute;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The routes that a person may use, through a delegating caller (ADR-030, F012-01). A route that is not listed is
 * refused to such a caller: publications, invalidations, snapshots and reconciliation stay routes of workloads.
 */
public final class HumanRoutes {

    private static final String BASE = "/internal/v1";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private HumanRoutes() {}

    public static List<DelegatedRoute> all() {
        return List.of(
                change("/board/events/{id}", "s14.board.set"),
                change("/offers/{id}", "s14.offer.control"),
                change("/board/takedown", "s14.board.takedown"),
                DelegatedRoute.read("GET", BASE + "/board/events/{id}"),
                DelegatedRoute.read("GET", BASE + "/offers/{id}"),
                DelegatedRoute.read("GET", BASE + "/board/live"));
    }

    private static DelegatedRoute change(String path, String operation) {
        return DelegatedRoute.mutate("POST", BASE + path, operation, HumanRoutes::idempotencyKey);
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
