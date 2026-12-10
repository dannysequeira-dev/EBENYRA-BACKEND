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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
        CONFLICT,
        /** The command arrives twice and the caller sees the first answer. */
        DUPLICATE
    }

    /**
     * Stops the next matching exchange, either before the owner sees it or after the owner has
     * answered. A test waits for it to arrive and then decides what happens, so nothing depends on
     * timing.
     */
    final class Hold {

        private final String pathSuffix;
        private final boolean afterOwner;
        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CompletableFuture<Boolean> decision = new CompletableFuture<>();
        private volatile int ownerStatus;

        private Hold(String pathSuffix, boolean afterOwner) {
            this.pathSuffix = pathSuffix;
            this.afterOwner = afterOwner;
        }

        /** Waits until the exchange is stopped here. */
        void awaitArrival() {
            try {
                if (!arrived.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("No request for " + pathSuffix + " arrived");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }

        /** The owner's status, once it has answered. */
        int ownerStatus() {
            return ownerStatus;
        }

        /** Lets the exchange continue. */
        void release() {
            decision.complete(true);
        }

        /** The caller never gets an answer. */
        void drop() {
            decision.complete(false);
        }

        private boolean awaitDecision() {
            arrived.countDown();
            return decision.join();
        }
    }

    private final List<Hold> holds = new CopyOnWriteArrayList<>();

    private record Fault(Mode mode, String pathSuffix) {}

    private final HttpServer server;
    private final HttpClient client =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private volatile URI target;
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

    /** Sends later requests to another instance of the owner. */
    void retarget(URI other) {
        this.target = other;
    }

    Hold holdBeforeDelivery(String pathSuffix) {
        return hold(pathSuffix, false);
    }

    Hold holdAfterOwnerAnswered(String pathSuffix) {
        return hold(pathSuffix, true);
    }

    private Hold hold(String pathSuffix, boolean afterOwner) {
        Hold hold = new Hold(pathSuffix, afterOwner);
        holds.add(hold);
        return hold;
    }

    /** The first hold that waits for this path. Each hold stops one exchange. */
    private synchronized Hold claim(String path) {
        for (Hold hold : holds) {
            if (path.endsWith(hold.pathSuffix)) {
                holds.remove(hold);
                return hold;
            }
        }
        return null;
    }

    /** Applies to every matching request until {@link #heal()}. */
    void inject(Mode mode, String pathSuffix) {
        injected.set(0);
        fault = new Fault(mode, pathSuffix);
    }

    void heal() {
        fault = new Fault(Mode.PASS, "");
        holds.forEach(Hold::drop);
        holds.clear();
    }

    int injectedCount() {
        return injected.get();
    }

    private void handle(HttpExchange exchange) throws IOException {
        Fault current = fault;
        boolean matches = current.mode() != Mode.PASS
                && exchange.getRequestURI().getPath().endsWith(current.pathSuffix());
        byte[] body = exchange.getRequestBody().readAllBytes();
        Hold hold = claim(exchange.getRequestURI().getPath());
        if (hold != null && !hold.afterOwner && !hold.awaitDecision()) {
            exchange.close();
            return;
        }
        if (hold != null && hold.afterOwner) {
            HttpResponse<byte[]> answered = forward(exchange, body);
            hold.ownerStatus = answered.statusCode();
            if (hold.awaitDecision()) {
                respond(exchange, answered.statusCode(), answered.body());
            } else {
                exchange.close();
            }
            return;
        }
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
        if (matches && current.mode() == Mode.DUPLICATE) {
            injected.incrementAndGet();
            HttpResponse<byte[]> again = forward(exchange, body);
            // The owner must answer a repeated command exactly as it answered it the first time.
            if (again.statusCode() != response.statusCode() || !Arrays.equals(again.body(), response.body())) {
                respond(exchange, 599, "{}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            respond(exchange, response.statusCode(), response.body());
            return;
        }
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
        for (String header : new String[] {
            "Authorization", "Content-Type", "X-Correlation-Id", "Ebenyra-Recovery-Epoch", "Ebenyra-Recovery-Mode"
        }) {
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
