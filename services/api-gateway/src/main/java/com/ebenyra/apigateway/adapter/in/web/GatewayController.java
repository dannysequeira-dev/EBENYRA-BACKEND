package com.ebenyra.apigateway.adapter.in.web;

import com.ebenyra.apigateway.application.GatewayService;
import com.ebenyra.apigateway.domain.Routes;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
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

    private final GatewayService gateway;

    public GatewayController(GatewayService gateway) {
        this.gateway = gateway;
    }

    @RequestMapping(
            value = {"/player/**", "/staff/**", "/partner/**"},
            method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<byte[]> forward(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, HttpServletRequest request)
            throws IOException {
        Routes.Match match = gateway.route(caller, request.getMethod(), request.getRequestURI());
        String query = request.getQueryString();
        if (query != null && (query.length() > 2048 || !query.matches("[A-Za-z0-9=&._~:+%-]*"))) {
            throw Problem.invalid("INVALID_REQUEST", "The query holds characters that are not passed on");
        }
        requireScope(caller, request);
        byte[] body = null;
        if ("POST".equals(request.getMethod())) {
            String type = request.getContentType();
            if (type == null || !type.toLowerCase(java.util.Locale.ROOT).startsWith("application/json")) {
                throw Problem.invalid("INVALID_REQUEST", "A JSON body is required");
            }
            body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                throw Problem.invalid("REQUEST_TOO_LARGE", "The body is larger than 256 KiB");
            }
        }
        // Present and well formed, or the request would not have been authenticated.
        String token = request.getHeader(HttpHeaders.AUTHORIZATION).substring("Bearer ".length());
        var reply = gateway.forward(caller, match, query, token, body);
        var response = ResponseEntity.status(reply.status());
        if (reply.contentType() != null) {
            response.header(HttpHeaders.CONTENT_TYPE, reply.contentType());
        }
        return response.header(HttpHeaders.CACHE_CONTROL, "no-store").body(reply.body());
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
