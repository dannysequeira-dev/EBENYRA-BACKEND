package com.ebenyra.apigateway.adapter.in.web;

import com.ebenyra.apigateway.application.EdgeService;
import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.RequestedScope;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.infrastructure.delegatedcontext.RequestBinding;
import com.ebenyra.infrastructure.edgeauthentication.EdgeAudience;
import com.ebenyra.infrastructure.edgeauthentication.EdgeCookies;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRequest;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * One request of a person, after the edge filter: places, scope, exchange with S02 and the call of the owner. Nothing of
 * the request but its body and its query goes on, so no header of a browser reaches a service.
 */
public class EdgeHandler {

    static final int MAX_BODY = 65_536;
    private static final Duration DEVICE_LIFE = Duration.ofDays(90);
    /** A body of a person is read before S02 has judged anything, so it gets little time. */
    private static final Duration BODY_TIME = Duration.ofSeconds(3);

    private static final Pattern PATH_TENANT = Pattern.compile("/tenants/([0-9a-fA-F-]{36})/");
    private static final Duration ENDING_LIFE = Duration.ofHours(12);
    private static final int MOST_ENDING = 4;
    private static final Duration PRE_LOGIN_LIFE = Duration.ofMinutes(10);
    /** What S02 reads from the gateway only; a browser that states one is refused. */
    private static final Set<String> OWN_FIELDS =
            Set.of("handle", "host", "source", "deviceToken", "previousHandle", "browserToken");

    private static final Pattern QUERY = Pattern.compile("(?:[A-Za-z0-9=&._~:+-]++|%[0-9A-Fa-f]{2})*+");
    private static final Pattern PAGE_VALUE = Pattern.compile("[A-Za-z0-9_-]{1,256}");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String JSON_TYPE = "application/json";

    private final EdgeService edges;

    public EdgeHandler(EdgeService edges) {
        this.edges = edges;
    }

    public void handle(EdgeRequest edge, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var match = EdgeOperations.find(request.getMethod(), request.getRequestURI())
                .orElseThrow(Problem::notFound);
        EdgeOperation operation = match.operation();
        // A cookie proves nothing until S02 has accepted the session that it names.
        try (var _ = edges.admit(
                SourceGroup.of(edge.source()), edge.audience() == EdgeAudience.STAFF, !edges.accepted(edge.handle()))) {
            if (operation.kind() == EdgeOperation.Kind.CALLBACK) {
                callback(edge, match, request, response);
            } else if (operation.kind() == EdgeOperation.Kind.DELEGATED) {
                delegated(edge, match, request, response);
            } else {
                identity(edge, match, request, response);
            }
            // Written out while the place is still held.
            response.flushBuffer();
        }
    }

    private void delegated(
            EdgeRequest edge, EdgeOperations.Match match, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        EdgeOperation operation = match.operation();
        String query = query(request);
        RequestedScope scope = scope(edge, request);
        if (scope == null) {
            EdgeService.Book book = edges.book(edge.host());
            if (book.refusal() != null) {
                answer(response, edge, translate(book.refusal()), false);
                return;
            }
            scope = book.scope();
            RequestedScope chosen = stated(request);
            // A brand host has one book: another one is not visible from here.
            if (chosen != null && !chosen.equals(scope)) {
                throw Problem.notFound();
            }
        }
        requireQueryScope(request, scope);
        byte[] body = operation.write() ? body(request) : null;
        String key = null;
        String hash = null;
        if (operation.write()) {
            key = operationKey(operation, scope, match.target(), body);
            hash = RequestBinding.hash(operation.method(), match.target(), query, body);
        }
        EdgeService.Outcome outcome = edges.delegate(new EdgeService.Delegation(
                operation,
                match.target(),
                query,
                body,
                edge.handle(),
                edge.audience() == EdgeAudience.PLAYER ? edge.host() : null,
                scope,
                key,
                hash));
        Reply reply = outcome.reply();
        // Only a route that needs a session shows that S02 judged the handle.
        if (!outcome.refused() && reply.status() < 300 && operation.door() == EdgeOperation.Door.SESSION) {
            edges.judged(edge.handle(), true);
        }
        boolean sessionEnded = false;
        if (outcome.refused()) {
            sessionEnded = sessionInvalid(reply);
            if (sessionEnded) {
                edges.judged(edge.handle(), false);
            }
            reply = translate(reply);
        } else if (reply.status() == 401 || (reply.status() >= 500 && reply.status() != 503)) {
            // A refused credential or context is a fault of ours, not of the person.
            reply = error(503, "UPSTREAM_UNAVAILABLE", "The service gave no usable answer", true);
        }
        answer(response, edge, reply, sessionEnded);
    }

    private void identity(
            EdgeRequest edge, EdgeOperations.Match match, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        EdgeOperation operation = match.operation();
        if (operation.kind() == EdgeOperation.Kind.SIGN_OUT) {
            signOut(edge, match, request, response);
            return;
        }
        boolean post = "POST".equals(operation.method());
        ObjectNode body = post ? object(body(request)) : JSON.createObjectNode();
        if (OWN_FIELDS.stream().anyMatch(body::has)) {
            throw Problem.invalid("INVALID_REQUEST", "The body states a field that the edge states");
        }
        if (operation.scoped()) {
            bind(scope(edge, request), match.target(), body);
        }
        state(body, operation, edge);
        if (operation.write()) {
            edges.forget(edge.handle());
        }
        Reply answered = edges.identity(match.target(), JSON.writeValueAsBytes(body));
        boolean sessionEnded = sessionInvalid(answered);
        Reply reply = translate(answered);
        if (sessionEnded) {
            edges.judged(edge.handle(), false);
        } else if (reply.status() < 300 && operation.door() == EdgeOperation.Door.SESSION) {
            edges.judged(edge.handle(), true);
        }
        answer(response, edge, reply.status() < 300 ? cookies(response, edge, reply) : reply, sessionEnded);
    }

    /**
     * Ends the session of the cookie and every one whose earlier sign-out got no answer. The browser is signed out
     * whatever happens; a handle leaves the {@code -ending} cookie only after a definite answer about it, because that
     * is the only copy of a session that may still live.
     */
    private void signOut(
            EdgeRequest edge, EdgeOperations.Match match, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        EdgeOperation operation = match.operation();
        List<String> waiting = endingHandles(request, ending(edge.audience()));
        Set<String> handles = new LinkedHashSet<>();
        if (edge.handle() != null) {
            handles.add(edge.handle());
        }
        handles.addAll(waiting);
        if (handles.isEmpty()) {
            answer(response, edge, error(401, "UNAUTHENTICATED", "Sign in", false), false);
            return;
        }
        ObjectNode asked = object(body(request));
        if (OWN_FIELDS.stream().anyMatch(asked::has)) {
            throw Problem.invalid("INVALID_REQUEST", "The body states a field that the edge states");
        }
        Reply first = null;
        boolean firstEnded = false;
        List<String> unanswered = new ArrayList<>();
        for (String handle : handles) {
            var one = new EdgeRequest(
                    edge.audience(), edge.host(), handle, edge.device(), edge.browserToken(), edge.source());
            ObjectNode body = asked.deepCopy();
            state(body, operation, one);
            edges.forget(handle);
            Reply reply;
            boolean ended = false;
            try {
                Reply answered = edges.identity(match.target(), JSON.writeValueAsBytes(body));
                ended = sessionInvalid(answered);
                reply = translate(answered);
            } catch (Problem silent) {
                reply = error(503, "AUTHORITY_UNAVAILABLE", "The session could not be ended at the authority", true);
            }
            if (reply.status() >= 500) {
                unanswered.add(handle);
            } else {
                edges.judged(handle, false);
            }
            if (first == null) {
                first = reply;
                firstEnded = ended;
                edge = one;
            }
        }
        response.addHeader(HttpHeaders.SET_COOKIE, EdgeCookies.remove(EdgeCookies.session(edge.audience())));
        if (!unanswered.isEmpty()) {
            response.addHeader(
                    HttpHeaders.SET_COOKIE,
                    EdgeCookies.set(
                            ending(edge.audience()),
                            String.join(".", unanswered.subList(0, Math.min(MOST_ENDING, unanswered.size()))),
                            ENDING_LIFE,
                            false));
        } else if (!waiting.isEmpty()) {
            response.addHeader(HttpHeaders.SET_COOKIE, EdgeCookies.remove(ending(edge.audience())));
        }
        answer(response, edge, first.status() < 300 ? cookies(response, edge, first) : first, firstEnded);
    }

    /** The handles of the {@code -ending} cookie; none when there are two cookies of the name or one is malformed. */
    private static List<String> endingHandles(HttpServletRequest request, String name) {
        List<String> found = new ArrayList<>();
        Cookie[] cookies = request.getCookies();
        for (Cookie cookie : cookies == null ? new Cookie[0] : cookies) {
            if (!name.equals(cookie.getName())) {
                continue;
            }
            List<String> values = List.of(cookie.getValue().split("\\.", MOST_ENDING + 1));
            if (!found.isEmpty()
                    || values.size() > MOST_ENDING
                    || !values.stream()
                            .allMatch(value -> PAGE_VALUE.matcher(value).matches())) {
                return List.of();
            }
            found.addAll(values);
        }
        return found;
    }

    /** The return from a provider. Its query is read here, and neither logged nor passed on. */
    private void callback(
            EdgeRequest edge, EdgeOperations.Match match, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        Map<String, String> query = new LinkedHashMap<>();
        String raw = request.getQueryString();
        if (raw != null && raw.length() <= 4096) {
            for (String part : raw.split("&", -1)) {
                int equals = part.indexOf('=');
                if (equals > 0) {
                    try {
                        query.put(
                                part.substring(0, equals),
                                URLDecoder.decode(part.substring(equals + 1), StandardCharsets.UTF_8));
                    } catch (IllegalArgumentException malformed) {
                        throw Problem.invalid("INVALID_REQUEST", "The answer of the provider cannot be read");
                    }
                }
            }
        }
        ObjectNode body = JSON.createObjectNode();
        body.put("state", query.get("state"));
        body.put("code", query.get("code"));
        body.put("browserToken", edge.browserToken());
        state(body, match.operation(), edge);
        Reply reply = translate(edges.identity(match.target(), JSON.writeValueAsBytes(body)));
        response.addHeader(HttpHeaders.SET_COOKIE, EdgeCookies.remove(EdgeCookies.preLogin(edge.audience())));
        String next = "/";
        if (reply.status() < 300) {
            JsonNode answer = JSON.readTree(cookies(response, edge, reply).body());
            String status = answer.path("status").asString("");
            String challenge = answer.path("challenge").asString("");
            if (PAGE_VALUE.matcher(status).matches()) {
                // A fragment is never sent to a server or written to a log.
                next = "/?signIn=" + status
                        + (PAGE_VALUE.matcher(challenge).matches() ? "#challenge=" + challenge : "");
            }
        } else {
            next = "/?signIn=REFUSED";
        }
        response.setStatus(reply.status() < 300 ? 200 : reply.status());
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "default-src 'none'");
        response.getOutputStream()
                .write(("<!doctype html><meta charset=\"utf-8\"><meta http-equiv=\"refresh\" content=\"0;url=" + next
                                + "\"><title>Sign-in</title>")
                        .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The tenant that a staff command acts on, named by its path or its body, is the tenant of the stated scope, and the
     * platform scope is stated exactly when the command names no tenant. S02 judges the person either way.
     */
    private static void bind(RequestedScope scope, String target, ObjectNode body) {
        var matcher = PATH_TENANT.matcher(target);
        UUID path = matcher.find() ? identifier(matcher.group(1)) : null;
        UUID named = uuid(body, "tenantId");
        UUID book = uuid(body, "bookId");
        UUID tenant = path != null ? path : named;
        boolean agree = (path == null || named == null || path.equals(named))
                && (scope.kind() == RequestedScope.Kind.PLATFORM
                        ? tenant == null && book == null
                        // A book is stated only for a command that names one.
                        : scope.tenantId().equals(tenant)
                                && scope.covers(tenant, book)
                                && (scope.kind() != RequestedScope.Kind.BOOK || book != null));
        if (!agree) {
            throw Problem.invalid("INVALID_REQUEST", "The command names another scope than the request");
        }
    }

    private static UUID identifier(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "The tenant and the book are identifiers");
        }
    }

    private static boolean sessionInvalid(Reply reply) {
        return reply.status() >= 400 && "SESSION_INVALID".equals(code(reply));
    }

    private static String code(Reply reply) {
        try {
            return JSON.readTree(reply.body()).path("code").asString("");
        } catch (JacksonException unreadable) {
            return "";
        }
    }

    private static String ending(EdgeAudience audience) {
        return EdgeCookies.session(audience) + "-ending";
    }

    private static void state(ObjectNode body, EdgeOperation operation, EdgeRequest edge) {
        for (EdgeOperation.Field field : operation.inject()) {
            switch (field) {
                case HANDLE -> put(body, "handle", edge.handle());
                case HOST -> put(body, "host", edge.audience() == EdgeAudience.PLAYER ? edge.host() : null);
                case SOURCE -> put(body, "source", edge.source());
                case DEVICE -> put(body, "deviceToken", edge.device());
                case PREVIOUS -> put(body, "previousHandle", edge.handle());
                default -> throw new IllegalStateException("Unknown injected field " + field);
            }
        }
    }

    private static void put(ObjectNode body, String name, String value) {
        if (value != null) {
            body.put(name, value);
        }
    }

    /** Moves what only a cookie may hold out of the answer and into one. */
    private static Reply cookies(HttpServletResponse response, EdgeRequest edge, Reply reply) {
        JsonNode answer;
        try {
            answer = JSON.readTree(reply.body());
        } catch (JacksonException unreadable) {
            return error(503, "AUTHORITY_UNAVAILABLE", "Authority cannot be confirmed; try again shortly", true);
        }
        if (!(answer instanceof ObjectNode object)) {
            return reply;
        }
        cookie(response, object, "handle", EdgeCookies.session(edge.audience()), null, false);
        cookie(response, object, "deviceToken", EdgeCookies.device(edge.audience()), DEVICE_LIFE, false);
        cookie(response, object, "browserToken", EdgeCookies.preLogin(edge.audience()), PRE_LOGIN_LIFE, true);
        return new Reply(reply.status(), reply.contentType(), JSON.writeValueAsBytes(object));
    }

    private static void cookie(
            HttpServletResponse response, ObjectNode answer, String field, String name, Duration life, boolean lax) {
        JsonNode value = answer.remove(field);
        if (value != null
                && value.isString()
                && PAGE_VALUE.matcher(value.asString()).matches()) {
            response.addHeader(HttpHeaders.SET_COOKIE, EdgeCookies.set(name, value.asString(), life, lax));
        }
    }

    /** What S02 refuses, in the words of the edge. */
    private static Reply translate(Reply reply) {
        if (reply.status() < 400) {
            return reply;
        }
        String code = code(reply);
        if ("SESSION_INVALID".equals(code)) {
            return error(401, "UNAUTHENTICATED", "Sign in", false);
        }
        if ("STEP_UP_REQUIRED".equals(code)) {
            return error(401, "STEP_UP_REQUIRED", "Authenticate again for this", false);
        }
        if (reply.status() == 401 || (reply.status() >= 500 && reply.status() != 503)) {
            return error(503, "AUTHORITY_UNAVAILABLE", "Authority cannot be confirmed; try again shortly", true);
        }
        return reply;
    }

    private static Reply error(int status, String code, String message, boolean retryable) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("correlationId", MDC.get(CorrelationFilter.MDC_KEY));
        error.put("retryable", retryable);
        return new Reply(status, JSON_TYPE, JSON.writeValueAsBytes(error));
    }

    /**
     * The cookie goes only when S02 said that its handle is no session, and not when a call just replaced that handle:
     * the answer of the old one must not remove the new cookie.
     */
    private void answer(HttpServletResponse response, EdgeRequest edge, Reply reply, boolean sessionEnded)
            throws IOException {
        if (sessionEnded && !edges.changed(edge.handle())) {
            response.addHeader(HttpHeaders.SET_COOKIE, EdgeCookies.remove(EdgeCookies.session(edge.audience())));
        }
        response.setStatus(reply.status());
        if (reply.contentType() != null) {
            response.setContentType(reply.contentType());
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getOutputStream().write(reply.body());
    }

    /** Staff always name their scope; a player's comes from the host and is answered by null here. */
    private static RequestedScope scope(EdgeRequest edge, HttpServletRequest request) {
        if (edge.audience() == EdgeAudience.PLAYER) {
            return null;
        }
        RequestedScope stated = stated(request);
        if (stated == null) {
            throw Problem.invalid("SCOPE_REQUIRED", "Name the scope with Ebenyra-Scope");
        }
        return stated;
    }

    private static RequestedScope stated(HttpServletRequest request) {
        var values = request.getHeaders("Ebenyra-Scope");
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        if (values.hasMoreElements()) {
            throw Problem.invalid("INVALID_REQUEST", "Name one scope");
        }
        return RequestedScope.parse(value)
                .orElseThrow(() -> Problem.invalid("INVALID_REQUEST", "The scope is not well formed"));
    }

    private static String query(HttpServletRequest request) {
        String query = request.getQueryString();
        if (query != null && (query.length() > 2048 || !QUERY.matcher(query).matches())) {
            throw Problem.invalid("INVALID_REQUEST", "The query holds characters that are not passed on");
        }
        return query;
    }

    private static void requireQueryScope(HttpServletRequest request, RequestedScope scope) {
        String[] tenant = request.getParameterValues("tenantId");
        String[] book = request.getParameterValues("bookId");
        try {
            if ((tenant != null && (tenant.length != 1 || !scope.covers(UUID.fromString(tenant[0]), null)))
                    || (book != null && (book.length != 1 || !scope.covers(null, UUID.fromString(book[0]))))) {
                throw Problem.invalid("INVALID_REQUEST", "The query names another scope than the request");
            }
        } catch (IllegalArgumentException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "The tenant and the book are identifiers");
        }
    }

    /**
     * The identity of a change: the idempotency key of the body, or for a route without one a digest of tenant, book,
     * resource, expected version and body (design-closure, C5 clarification).
     */
    static String operationKey(EdgeOperation operation, RequestedScope scope, String resource, byte[] body) {
        JsonNode json = object(body);
        if (operation.key() == EdgeOperation.Key.DERIVED) {
            return RequestBinding.derivedKey(
                    String.valueOf(scope.tenantId()),
                    String.valueOf(scope.bookId()),
                    resource,
                    json.path("expectedVersion").asString(""),
                    Digests.sha256Hex(body));
        }
        JsonNode key = json.path("idempotencyKey");
        if (!key.isString() || !key.asString().matches("[A-Za-z0-9._:-]{1,128}")) {
            throw Problem.invalid("INVALID_REQUEST", "An idempotencyKey is required");
        }
        return key.asString();
    }

    private static UUID uuid(JsonNode body, String name) {
        JsonNode value = body.path(name);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        try {
            return UUID.fromString(value.asString(""));
        } catch (IllegalArgumentException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "The tenant and the book are identifiers");
        }
    }

    private static ObjectNode object(byte[] body) {
        try {
            if (JSON.readTree(body) instanceof ObjectNode object) {
                return object;
            }
        } catch (JacksonException unreadable) {
            throw Problem.invalid("INVALID_REQUEST", "A JSON object is required");
        }
        throw Problem.invalid("INVALID_REQUEST", "A JSON object is required");
    }

    private static byte[] body(HttpServletRequest request) throws IOException {
        String type = request.getContentType();
        if (type == null || !type.toLowerCase(Locale.ROOT).startsWith(JSON_TYPE)) {
            throw Problem.invalid("INVALID_REQUEST", "A JSON body is required");
        }
        return GatewayController.body(request, MAX_BODY, "64 KiB", BODY_TIME);
    }
}
