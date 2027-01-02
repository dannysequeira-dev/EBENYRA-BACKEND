package com.ebenyra.apigateway.adapter.in.web;

import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.edgeauthentication.EdgeRequest;
import com.ebenyra.infrastructure.platform.Caller;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * The edge of the three audiences. It reads the path as received, so that no encoded or dotted form reaches a route,
 * and passes on the token, a bounded JSON body and the query; every other header stays here.
 */
@RestController
public class GatewayController {

    private static final int MAX_BODY = 262_144;
    private static final Duration BODY_TIME = Duration.ofSeconds(10);
    private static final Pattern QUERY = Pattern.compile("(?:[A-Za-z0-9=&._~:+-]++|%[0-9A-Fa-f]{2})*+");

    private final GatewayService gateway;
    private final EdgeHandler people;

    public GatewayController(GatewayService gateway, EdgeHandler people) {
        this.gateway = gateway;
        this.people = people;
    }

    @RequestMapping(
            value = {"/player/**", "/staff/**", "/partner/**"},
            method = {RequestMethod.GET, RequestMethod.POST})
    public void forward(
            @RequestAttribute(name = Caller.ATTRIBUTE, required = false) Caller caller,
            @RequestAttribute(name = EdgeRequest.ATTRIBUTE, required = false) EdgeRequest edge,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        if (edge != null) {
            people.handle(edge, request, response);
            return;
        }
        // The edge filter hands on a caller or a request of a person; with neither there is no route.
        if (caller == null) {
            throw Problem.notFound();
        }
        Routes.Match match = gateway.route(caller, request.getMethod(), request.getRequestURI());
        String query = request.getQueryString();
        if (query != null && (query.length() > 2048 || !QUERY.matcher(query).matches())) {
            throw Problem.invalid("INVALID_REQUEST", "The query holds characters that are not passed on");
        }
        requireScope(caller, request);
        boolean post = "POST".equals(request.getMethod());
        String type = request.getContentType();
        if (post && (type == null || !type.toLowerCase(Locale.ROOT).startsWith("application/json"))) {
            throw Problem.invalid("INVALID_REQUEST", "A JSON body is required");
        }
        // Present and well formed, or the request would not have been authenticated.
        String token = request.getHeader(HttpHeaders.AUTHORIZATION).substring("Bearer ".length());
        try (var _ = gateway.admit(caller, match)) {
            Reply reply = gateway.forward(match, query, token, post ? body(request, MAX_BODY, "256 KiB") : null);
            response.setStatus(reply.status());
            if (reply.contentType() != null) {
                response.setContentType(reply.contentType());
            }
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.getOutputStream().write(reply.body());
            // Written out while the place is still held.
            response.flushBuffer();
        }
    }

    /** The body, within its size and its time: a caller that trickles does not hold a place for long. */
    static byte[] body(HttpServletRequest request, int limit, String limitName) throws IOException {
        return body(request, limit, limitName, BODY_TIME);
    }

    static byte[] body(HttpServletRequest request, int limit, String limitName, Duration time) throws IOException {
        long deadline = System.nanoTime() + time.toNanos();
        var body = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        var input = request.getInputStream();
        for (int read = input.read(chunk); read >= 0; read = input.read(chunk)) {
            body.write(chunk, 0, read);
            if (body.size() > limit) {
                throw Problem.invalid("REQUEST_TOO_LARGE", "The body is larger than " + limitName);
            }
            if (System.nanoTime() - deadline > 0) {
                throw Problem.invalid("REQUEST_TOO_SLOW", "The body did not arrive in time");
            }
        }
        return body.toByteArray();
    }

    /** A scope named in the query is refused here already; the service behind judges it again. */
    private static void requireScope(Caller caller, HttpServletRequest request) {
        String[] tenant = request.getParameterValues("tenantId");
        String[] book = request.getParameterValues("bookId");
        if (tenant == null && book == null) {
            return;
        }
        if (tenant == null || book == null || tenant.length != 1 || book.length != 1) {
            throw Problem.invalid("INVALID_REQUEST", "Name one tenant and one book");
        }
        try {
            caller.scope(UUID.fromString(tenant[0]), UUID.fromString(book[0]));
        } catch (IllegalArgumentException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "The tenant and the book are identifiers");
        }
    }
}
