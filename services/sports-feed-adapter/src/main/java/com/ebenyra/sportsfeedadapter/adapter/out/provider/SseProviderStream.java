package com.ebenyra.sportsfeedadapter.adapter.out.provider;

import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.domain.ProviderMessage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pulls server-sent events of one configured sandbox endpoint, resuming with Last-Event-ID. A read is bounded in
 * size and time: it follows no redirect, takes its address from configuration only and logs no credential.
 */
public final class SseProviderStream extends BoundedProviderStream {

    private final HttpClient http;
    private final URI url;
    private final String token;
    private final Duration window;

    public SseProviderStream(URI url, String token, JsonMapper json, TransportPolicy transport, Duration window) {
        super(json);
        if (url == null || token == null || token.isBlank()) {
            throw new IllegalStateException("The provider URL and credential are required");
        }
        transport.requireSecureTarget(url);
        this.http = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        this.url = url;
        this.token = token;
        this.window = window;
    }

    @Override
    public List<ProviderMessage> read(String afterCursor) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote read must not run inside a database transaction");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(url)
                .timeout(Duration.ofSeconds(5))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + token)
                .GET();
        if (afterCursor != null) {
            request.header("Last-Event-ID", afterCursor);
        }
        try {
            HttpResponse<InputStream> response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw BoundedProviderStream.unavailable();
                }
                byte[] collected = collect(body);
                List<ProviderMessage> messages = events(new String(collected, StandardCharsets.UTF_8));
                if (messages.isEmpty() && collected.length > BoundedProviderStream.MAX_BYTES) {
                    throw BoundedProviderStream.malformed();
                }
                return messages;
            }
        } catch (IOException e) {
            throw BoundedProviderStream.unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw BoundedProviderStream.unavailable();
        }
    }

    /**
     * An event stream stays open, so the read is bounded in time and size: the body is closed when the window ends and
     * what arrived until then is read.
     */
    private byte[] collect(InputStream body) throws IOException {
        AtomicBoolean ended = new AtomicBoolean();
        CompletableFuture<Void> closer = CompletableFuture.runAsync(
                () -> {
                    ended.set(true);
                    try {
                        body.close();
                    } catch (IOException ignored) {
                        // The read below reports the closed stream.
                    }
                },
                CompletableFuture.delayedExecutor(window.toMillis(), TimeUnit.MILLISECONDS));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        try {
            for (int read = body.read(chunk); read >= 0; read = body.read(chunk)) {
                bytes.write(chunk, 0, read);
                // What arrived complete is delivered, so that a backlog is worked off batch by batch.
                if (bytes.size() > BoundedProviderStream.MAX_BYTES) {
                    break;
                }
            }
        } catch (IOException e) {
            if (!ended.get()) {
                throw e;
            }
        } finally {
            closer.cancel(false);
        }
        return bytes.toByteArray();
    }

    /** Events end with a blank line; an unfinished last one is left for the next read. */
    private List<ProviderMessage> events(String text) {
        List<String> events = new ArrayList<>();
        StringBuilder data = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String content = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (content.startsWith("data:")) {
                data.append(content.substring(5).stripLeading()).append('\n');
            } else if (content.isEmpty() && !data.isEmpty()) {
                events.add(data.toString());
                data.setLength(0);
            }
        }
        return batch(events);
    }
}
