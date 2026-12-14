package com.ebenyra.infrastructure.recoveryadmission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import com.ebenyra.infrastructure.platform.TransportProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** How the answer of the control plane becomes a lease, a retryable failure or the one refusal that sticks. */
class HttpFenceLeaseClientTest {

    private HttpServer server;
    private volatile int status;
    private volatile String body;
    private final AtomicInteger asked = new AtomicInteger();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/recovery-control/leases", exchange -> {
            asked.incrementAndGet();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpFenceLeaseClient client() {
        FenceProperties properties = new FenceProperties(
                "sandbox",
                "test",
                "wallet",
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                "token",
                "key",
                0,
                Set.of(),
                Set.of(),
                1,
                false,
                null,
                null,
                null);
        return new HttpFenceLeaseClient(
                properties, new TransportPolicy(new TransportProperties(true, null), new MockEnvironment(), null));
    }

    private void request() {
        client().request("0".repeat(32), new GateView.State(1, "OPEN", 5));
    }

    @Test
    void aConflictWithTheRegressionCodeIsTheStickyRefusal() {
        status = 409;
        body = "{\"code\":\"RECOVERY_WATERMARK_REGRESSION\",\"message\":\"m\",\"retryable\":false}";

        assertThatThrownBy(this::request).isInstanceOfSatisfying(Problem.class, problem -> {
            assertThat(problem.code()).isEqualTo(LeaseSource.WATERMARK_REGRESSION);
            assertThat(problem.kind()).isEqualTo(ErrorKind.CONFLICT);
            assertThat(problem.retryable()).isFalse();
        });
    }

    @Test
    void anythingElseIsNoAnswerAndRetryable() {
        for (Object[] other : new Object[][] {
            {409, "{\"code\":\"TRUST_REQUIRED\"}"},
            {500, "{\"code\":\"RECOVERY_WATERMARK_REGRESSION\"}"},
            {409, "not json"},
            {409, "{\"message\":\"no code\"}"},
            {503, "{\"code\":\"RECOVERY_FENCE_UNAVAILABLE\"}"}
        }) {
            status = (int) other[0];
            body = (String) other[1];

            assertThatThrownBy(this::request).isInstanceOfSatisfying(Problem.class, problem -> {
                assertThat(problem.code()).isEqualTo("RECOVERY_FENCE_UNAVAILABLE");
                assertThat(problem.retryable()).isTrue();
            });
        }
        assertThat(asked).hasValue(5);
    }
}
