package com.ebenyra.websocketgateway.adapter.in.web;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.LiveService;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * The handshake, which is where a live connection is authenticated: an allowed origin, and a single-use ticket offered
 * as a subprotocol, so that it appears in no address. The ticket is never echoed or logged.
 */
public class TicketHandshake implements HandshakeInterceptor {

    public static final String PROTOCOL = "ebenyra.realtime.v1";
    static final String SESSION = "ebenyra.session";
    private static final String TICKET = "ticket.";

    private static final Logger LOG = LoggerFactory.getLogger(TicketHandshake.class);

    private final LiveService live;
    private final Set<String> origins;

    public TicketHandshake(LiveService live, Set<String> origins) {
        this.live = live;
        this.origins = Set.copyOf(origins);
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler handler,
            Map<String, Object> attributes) {
        String origin = request.getHeaders().getOrigin();
        List<String> offered = request.getHeaders().getOrEmpty("Sec-WebSocket-Protocol").stream()
                .flatMap(value -> Arrays.stream(value.split(",")))
                .map(String::trim)
                .toList();
        String ticket = offered.stream()
                .filter(value -> value.startsWith(TICKET))
                .map(value -> value.substring(TICKET.length()))
                .findFirst()
                .orElse("");
        if (origin == null
                || !origins.contains(origin)
                || !offered.contains(PROTOCOL)
                || !ticket.matches("[A-Za-z0-9_-]{16,128}")) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        try {
            attributes.put(SESSION, live.admit(ticket));
            return true;
        } catch (Problem refused) {
            LOG.info("A live handshake was refused: {}", refused.code());
            response.setStatusCode(
                    refused.kind() == ErrorKind.UNAVAILABLE ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.FORBIDDEN);
            return false;
        }
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception failed) {
        // Nothing is held for a handshake that fails.
    }
}
