package com.ebenyra.e2e;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** A black-box network fault injector between Transactions and a downstream service. */
final class FaultProxy implements AutoCloseable {

    enum Mode {
        PASS,
        /** The command never reaches the owner. */
        NOT_DELIVERED,
        /** The owner commits, then the response is lost. */
        RESPONSE_LOST,
        /** The owner reports a payload conflict that retrying cannot fix. */
        CONFLICT
    }

    private record Fault(Mode mode, String pathSuffix) {}

    private final HttpServer server;
    private final HttpClient client =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final URI target;
    private final AtomicInteger injected = new AtomicInteger();
    private volatile Fault fault = new Fault(Mode.PASS, "");

    FaultProxy(URI target) throws IOException {
        this.target = target;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** Applies to every matching request until {@link #heal()}. */
    void inject(Mode mode, String pathSuffix) {
        injected.set(0);
        fault = new Fault(mode, pathSuffix);
    }

    void heal() {
        fault = new Fault(Mode.PASS, "");
    }

    int injectedCount() {
        return injected.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        Fault current = fault;
        boolean matches = current.mode() != Mode.PASS
                && exchange.getRequestURI().getPath().endsWith(current.pathSuffix());
        byte[] body = exchange.getRequestBody().readAllBytes();
        if (matches && current.mode() == Mode.NOT_DELIVERED) {
            injected.incrementAndGet();
            exchange.close();
            return;
        }
        if (matches && current.mode() == Mode.CONFLICT) {
            injected.incrementAndGet();
            respond(exchange, 409, "{\"code\":\"IDEMPOTENCY_CONFLICT\"}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        HttpResponse<byte[]> response = forward(exchange, body);
        if (matches) {
            injected.incrementAndGet();
            exchange.close();
            return;
        }
        respond(exchange, response.statusCode(), response.body());
    }

    private HttpResponse<byte[]> forward(HttpExchange exchange, byte[] body) throws IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(target.resolve(exchange.getRequestURI()))
                .method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(body));
        for (String header : new String[] {"Authorization", "Content-Type", "X-Correlation-Id"}) {
            String value = exchange.getRequestHeaders().getFirst(header);
            if (value != null) {
                request.header(header, value);
            }
        }
        try {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        client.close();
    }
}
