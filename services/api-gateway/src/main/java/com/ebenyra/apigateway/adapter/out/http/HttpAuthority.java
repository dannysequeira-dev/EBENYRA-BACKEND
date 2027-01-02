package com.ebenyra.apigateway.adapter.out.http;

import com.ebenyra.apigateway.application.port.Authority;
import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** S02 over HTTP. A silent, slow or faulty S02 is answered as an unavailable authority; nothing is extended. */
public final class HttpAuthority implements Authority {

    private static final String BASE = "/internal/v1/identity";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Upstreams upstreams;
    private final String token;

    public HttpAuthority(Upstreams upstreams, String token) {
        this.upstreams = upstreams;
        this.token = token;
    }

    @Override
    public Answer evaluate(Question question) {
        Map<String, Object> body = new LinkedHashMap<>();
        put(body, "handle", question.handle());
        put(body, "host", question.host());
        body.put("target", question.target());
        body.put("required", question.required());
        body.put("optional", question.optional());
        body.put("scopeKind", question.scope().kind().name());
        put(body, "tenantId", question.scope().tenantId());
        put(body, "bookId", question.scope().bookId());
        body.put("accessClass", question.write() ? "MUTATE" : "READ");
        put(body, "operation", question.operation());
        put(body, "operationKey", question.operationKey());
        put(body, "requestHash", question.requestHash());
        body.put("activity", question.handle() != null);
        Reply reply = post(BASE + "/evaluations", body);
        if (reply.status() != 200) {
            boolean unknown = "SESSION_INVALID".equals(code(reply.body()));
            return new Answer(null, null, reply, unknown);
        }
        String context = read(reply.body()).path("context").asString("");
        if (context.isEmpty()) {
            throw unavailable();
        }
        return new Answer(context, subject(context), null, false);
    }

    @Override
    public Host resolve(String host) {
        Reply reply = post(BASE + "/hosts", Map.of("host", host));
        if (reply.status() != 200) {
            return new Host(null, null, reply);
        }
        JsonNode answer = read(reply.body());
        return new Host(
                UUID.fromString(answer.path("tenantId").asString("")),
                UUID.fromString(answer.path("bookId").asString("")),
                null);
    }

    private Reply post(String path, Map<String, ?> body) {
        try {
            return upstreams.send(new Upstreams.Forward(
                    EdgeOperations.IDENTITY, "POST", path, null, token, JSON.writeValueAsBytes(body)));
        } catch (Problem unanswered) {
            throw unavailable();
        }
    }

    /** The subject of the context, read for limits only: it came over the authenticated channel of S02. */
    private static String subject(String context) {
        String[] parts = context.split("\\.", -1);
        if (parts.length != 3) {
            throw unavailable();
        }
        return read(Base64.getUrlDecoder().decode(parts[1])).path("sub").asString("");
    }

    private static String code(byte[] refusal) {
        try {
            return JSON.readTree(refusal).path("code").asString("");
        } catch (JacksonException unreadable) {
            return "";
        }
    }

    private static JsonNode read(byte[] json) {
        try {
            return JSON.readTree(json);
        } catch (JacksonException unreadable) {
            throw unavailable();
        }
    }

    private static void put(Map<String, Object> body, String name, Object value) {
        if (value != null) {
            body.put(name, value);
        }
    }

    static Problem unavailable() {
        return new Problem(
                ErrorKind.UNAVAILABLE,
                "AUTHORITY_UNAVAILABLE",
                "Authority cannot be confirmed; try again shortly",
                true);
    }
}
