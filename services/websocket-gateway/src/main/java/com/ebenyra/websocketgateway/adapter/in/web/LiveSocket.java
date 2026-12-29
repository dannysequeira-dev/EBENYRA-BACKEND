package com.ebenyra.websocketgateway.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.websocketgateway.application.Client;
import com.ebenyra.websocketgateway.application.LiveService;
import com.ebenyra.websocketgateway.domain.Change;
import com.ebenyra.websocketgateway.domain.Filter;
import com.ebenyra.websocketgateway.domain.LiveSession;
import com.ebenyra.websocketgateway.domain.Message;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.SubProtocolCapable;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The protocol of a live connection: subscriptions in, views of change out. No command is accepted over it. */
public class LiveSocket extends TextWebSocketHandler implements SubProtocolCapable {

    private static final Logger LOG = LoggerFactory.getLogger(LiveSocket.class);
    private static final Set<String> FILTERS =
            Set.of("view", "sportId", "competitionId", "seasonId", "eventId", "marketId", "profileId");
    private static final int MAX_FRAME = 4096;
    private static final int SEND_MILLIS = 5_000;
    private static final int BUFFER_BYTES = 524_288;

    private final LiveService live;
    private final JsonMapper json;

    public LiveSocket(LiveService live, JsonMapper json) {
        this.live = live;
        this.json = json;
    }

    @Override
    public List<String> getSubProtocols() {
        return List.of(TicketHandshake.PROTOCOL);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        socket.setTextMessageSizeLimit(MAX_FRAME);
        // A client that does not take its messages is closed, never silently skipped.
        var bounded = new ConcurrentWebSocketSessionDecorator(socket, SEND_MILLIS, BUFFER_BYTES);
        live.connected(
                socket.getId(),
                (LiveSession) socket.getAttributes().get(TicketHandshake.SESSION),
                new SocketClient(bounded));
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        if (!live.heard(socket.getId())) {
            return;
        }
        String requestId = null;
        try {
            JsonNode frame = json.readTree(message.getPayload());
            requestId = text(frame, "requestId");
            String type = text(frame, "type");
            if ("SUBSCRIBE".equals(type)) {
                JsonNode scope = frame.path("scope");
                JsonNode filter = frame.path("filter");
                if (!filter.isMissingNode()
                        && !filter.isNull()
                        && (!filter.isObject() || !FILTERS.containsAll(filter.propertyNames()))) {
                    throw Problem.invalid("INVALID_REQUEST", "Unknown filter");
                }
                live.subscribe(
                        socket.getId(),
                        requestId,
                        UUID.fromString(scope.path("tenantId").asString("")),
                        UUID.fromString(scope.path("bookId").asString("")),
                        optional(scope, "profileId"),
                        new Filter(
                                text(frame, "channel"),
                                optional(filter, "view"),
                                identifier(filter, "sportId"),
                                identifier(filter, "competitionId"),
                                identifier(filter, "seasonId"),
                                identifier(filter, "eventId"),
                                identifier(filter, "marketId"),
                                identifier(filter, "profileId")),
                        text(frame, "afterCursor"));
            } else if ("UNSUBSCRIBE".equals(type)) {
                live.unsubscribe(socket.getId(), requestId, text(frame, "subscriptionId"));
            } else {
                live.refused(socket.getId(), requestId, "UNKNOWN_TYPE");
            }
        } catch (Problem refused) {
            live.refused(socket.getId(), requestId, refused.code());
        } catch (JacksonException | IllegalArgumentException damaged) {
            live.refused(socket.getId(), requestId, "INVALID_REQUEST");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        live.disconnected(socket.getId());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() && value.asString().length() <= 256 ? value.asString() : null;
    }

    /** Absent, or a well-formed value: a damaged filter is refused, never read as no filter. */
    private static String optional(JsonNode node, String field) {
        if (node.path(field).isMissingNode() || node.path(field).isNull()) {
            return null;
        }
        String value = text(node, field);
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", "A field is not a short text");
        }
        return value;
    }

    /** In the one form that the view writes. */
    private static String identifier(JsonNode node, String field) {
        String value = optional(node, field);
        return value == null ? null : UUID.fromString(value).toString();
    }

    private final class SocketClient implements Client {

        private final WebSocketSession socket;

        private SocketClient(WebSocketSession socket) {
            this.socket = socket;
        }

        @Override
        public void send(Message message) {
            try {
                socket.sendMessage(new TextMessage(json.writeValueAsString(frame(message))));
            } catch (IOException | RuntimeException failed) {
                LOG.debug("A live connection could not be written to and is closed", failed);
                end(CloseStatus.SESSION_NOT_RELIABLE);
            }
        }

        @Override
        public void close(Closing why) {
            end(new CloseStatus(
                    switch (why) {
                        case SESSION_ENDED -> 4401;
                        case PROTOCOL_VIOLATION -> 4400;
                        case TOO_MANY -> 4429;
                        case IDLE -> 4408;
                    }));
        }

        private void end(CloseStatus status) {
            try {
                socket.close(status);
            } catch (IOException failed) {
                LOG.debug("A live connection was already gone", failed);
            }
        }

        private ObjectNode frame(Message message) {
            ObjectNode frame = json.createObjectNode().put("schemaVersion", 1);
            switch (message) {
                case Message.Subscribed one ->
                    frame.put("type", "SUBSCRIBED")
                            .put("requestId", one.requestId())
                            .put("subscriptionId", one.subscriptionId())
                            .put("cursor", one.cursor());
                case Message.Delta one -> {
                    frame.put("type", "DELTA")
                            .put("subscriptionId", one.subscriptionId())
                            .put("previousCursor", one.previousCursor())
                            .put("cursor", one.cursor())
                            .put("asOf", one.asOf());
                    var changes = frame.putArray("changes");
                    for (Change change : one.changes()) {
                        var node = changes.addObject()
                                .put("sequence", change.sequence())
                                .put("eventId", change.eventId());
                        node.set("event", change.event() == null ? json.nullNode() : json.readTree(change.event()));
                        if (change.markets() != null) {
                            node.set("markets", json.readTree(change.markets()));
                        }
                    }
                }
                case Message.Ticker one -> {
                    frame.put("type", "TICKER")
                            .put("subscriptionId", one.subscriptionId())
                            .put("previousCursor", one.previousCursor())
                            .put("cursor", one.cursor());
                    var entries = frame.putArray("entries");
                    one.entries().forEach(entry -> entries.add(json.readTree(entry.json())));
                }
                case Message.ResnapshotRequired one ->
                    frame.put("type", "RESNAPSHOT_REQUIRED").put("subscriptionId", one.subscriptionId());
                case Message.Unsubscribed one ->
                    frame.put("type", "UNSUBSCRIBED")
                            .put("requestId", one.requestId())
                            .put("subscriptionId", one.subscriptionId());
                case Message.Refused one ->
                    frame.put("type", "ERROR")
                            .put("requestId", one.requestId())
                            .put("subscriptionId", one.subscriptionId())
                            .put("code", one.code());
                case Message.Stale one -> frame.put("type", "STALE");
                case Message.Heartbeat one ->
                    frame.put("type", "HEARTBEAT").put("at", one.at().toString());
            }
            return frame;
        }
    }
}
