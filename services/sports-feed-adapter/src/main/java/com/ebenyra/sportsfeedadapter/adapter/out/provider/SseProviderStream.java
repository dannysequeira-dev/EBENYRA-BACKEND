package com.ebenyra.sportsfeedadapter.adapter.out.provider;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.sportsfeedadapter.application.port.ProviderStream;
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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pulls server-sent events of one configured sandbox endpoint, resuming with Last-Event-ID. A read is bounded in
 * size and time: it follows no redirect, takes its address from configuration only and logs no credential.
 */
public final class SseProviderStream implements ProviderStream {

    private static final int MAX_BYTES = 262_144;
    private static final int MAX_EVENTS = 100;

    private final HttpClient http;
    private final URI url;
    private final String token;
    private final JsonMapper json;
    private final Duration window;

    public SseProviderStream(URI url, String token, JsonMapper json, TransportPolicy transport, Duration window) {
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
        this.json = json;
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
                    throw unavailable();
                }
                return events(new String(collect(body), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw unavailable();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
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
                if (bytes.size() > MAX_BYTES) {
                    throw unavailable();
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
        List<ProviderMessage> messages = new ArrayList<>();
        StringBuilder data = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            String content = line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
            if (content.startsWith("data:")) {
                data.append(content.substring(5).stripLeading()).append('\n');
            } else if (content.isEmpty() && !data.isEmpty()) {
                try {
                    messages.add(json.readValue(data.toString(), ProviderMessage.class));
                } catch (JacksonException malformed) {
                    // The readable ones before it are delivered; the next read starts at this one and reports it.
                    if (messages.isEmpty()) {
                        throw new Problem(
                                ErrorKind.UNAVAILABLE, "PROVIDER_MALFORMED", "The provider sent no contract", true);
                    }
                    break;
                }
                data.setLength(0);
                if (messages.size() == MAX_EVENTS) {
                    break;
                }
            }
        }
        return messages;
    }

    private static Problem unavailable() {
        return new Problem(ErrorKind.UNAVAILABLE, "PROVIDER_UNAVAILABLE", "The provider gave no usable answer", true);
    }
}
