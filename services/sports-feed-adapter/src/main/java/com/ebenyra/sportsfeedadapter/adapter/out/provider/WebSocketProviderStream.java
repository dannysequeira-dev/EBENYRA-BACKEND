package com.ebenyra.sportsfeedadapter.adapter.out.provider;

import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pulls one configured sandbox WebSocket endpoint. Each read connects with the credential, subscribes after the last
 * accepted cursor, collects what arrives for a bounded time and size, and closes. One text message is one proposal.
 */
public final class WebSocketProviderStream extends BoundedProviderStream {

    private final HttpClient http;
    private final URI url;
    private final String token;
    private final Duration window;

    public WebSocketProviderStream(URI url, String token, JsonMapper json, TransportPolicy transport, Duration window) {
        super(json);
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The provider URL and credential are required");
        }
        // Configured as http(s), so that the same transport rule covers it.
        transport.requireSecureTarget(url);
        boolean tls = "https".equalsIgnoreCase(url.getScheme());
        if (!tls && !"http".equalsIgnoreCase(url.getScheme())) {
            throw new IllegalStateException("The provider address is stated as http or https");
        }
        this.http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        this.url = URI.create(
                (tls ? "wss" : "ws") + url.toString().substring(url.getScheme().length()));
        this.token = token;
        this.window = window;
    }

    @Override
    public List<ProviderMessage> read(String afterCursor) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        Collector collector = new Collector();
        WebSocket socket = null;
        try {
            var opening = http.newWebSocketBuilder()
                    // Bounds the whole handshake, not only the TCP connect.
                    .connectTimeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + token)
                    .buildAsync(url, collector);
            try {
                socket = opening.get(6, TimeUnit.SECONDS);
            } catch (TimeoutException slow) {
                // One that still opens is not left behind.
                opening.thenAccept(WebSocket::abort);
                throw slow;
            }
            socket.sendText(
                            json().writeValueAsString(Map.of(
                                    "type", "subscribe", "after", afterCursor == null ? "" : afterCursor)),
                            true)
                    .get(2, TimeUnit.SECONDS);
            try {
                collector.ended.get(window.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException stillOpen) {
                // A stream stays open: what arrived within the window is the batch.
            }
            List<ProviderMessage> messages = batch(collector.received());
            if (messages.isEmpty() && collector.overflowed()) {
                throw BoundedProviderStream.malformed();
            }
            return messages;
        } catch (ExecutionException | TimeoutException failed) {
            throw BoundedProviderStream.unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BoundedProviderStream.unavailable();
        } finally {
            if (socket != null) {
                socket.abort();
            }
        }
    }

    /** Puts the parts of messages together. It asks for no more once the batch is full. */
    private static final class Collector implements WebSocket.Listener {

        private final CompletableFuture<Void> ended = new CompletableFuture<>();
        private final List<String> messages = new ArrayList<>();
        private final StringBuilder part = new StringBuilder();
        private int size;
        private boolean overflowed;

        synchronized boolean overflowed() {
            return overflowed;
        }

        synchronized List<String> received() {
            return List.copyOf(messages);
        }

        @Override
        public synchronized CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            size += data.length();
            if (size > BoundedProviderStream.MAX_BYTES) {
                overflowed = true;
                ended.complete(null);
                return null;
            }
            part.append(data);
            if (last) {
                messages.add(part.toString());
                part.setLength(0);
            }
            if (messages.size() == BoundedProviderStream.MAX_MESSAGES) {
                ended.complete(null);
            } else {
                socket.request(1);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            ended.complete(null);
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            ended.completeExceptionally(error);
        }
    }
}
