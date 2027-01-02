package com.ebenyra.apigateway.adapter.out.http;

import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Calls the configured services. No redirect is followed and nothing is retried. */
public final class HttpUpstreams implements Upstreams {

    private static final Logger LOG = LoggerFactory.getLogger(HttpUpstreams.class);
    private static final int MAX_REPLY = 2_097_152;

    private final Map<String, URI> targets;
    private final HttpClient client;
    private final Duration deadline;

    public HttpUpstreams(Map<String, URI> targets, Duration deadline, TransportPolicy transport) {
        targets.values().forEach(transport::requireSecureTarget);
        this.targets = Map.copyOf(targets);
        this.deadline = deadline;
        this.client = transport
                .configure(HttpClient.newBuilder())
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
    }

    @Override
    public Reply send(Forward forward) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A remote call must not run inside a database transaction");
        }
        URI base = targets.get(forward.upstream());
        if (base == null) {
            // An owner without an address is unavailable; nothing is sent.
            throw HttpAuthority.unavailable();
        }
        String address = base.toString().replaceAll("/$", "")
                + forward.path()
                + (forward.query() == null ? "" : "?" + forward.query());
        var request = HttpRequest.newBuilder(URI.create(address))
                .timeout(deadline)
                .header("Authorization", "Bearer " + forward.token())
                .method(
                        forward.method(),
                        "POST".equals(forward.method())
                                ? HttpRequest.BodyPublishers.ofByteArray(forward.body())
                                : HttpRequest.BodyPublishers.noBody());
        if ("POST".equals(forward.method())) {
            request.header("Content-Type", "application/json");
        }
        if (forward.context() != null) {
            request.header("Ebenyra-Delegated-Context", forward.context());
        }
        String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
        if (correlationId != null) {
            request.header(CorrelationFilter.HEADER, correlationId);
        }
        // One deadline for the whole exchange: the request timeout alone ends once the headers have arrived.
        var exchange = client.sendAsync(
                request.build(),
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_REPLY));
        try {
            var response = exchange.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
            return new Reply(
                    response.statusCode(),
                    response.headers().firstValue("Content-Type").orElse(null),
                    response.body());
        } catch (TimeoutException late) {
            exchange.cancel(true);
            throw unanswered(forward, "the deadline passed");
        } catch (ExecutionException failed) {
            throw unanswered(forward, failed.getCause().getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw unanswered(forward, "interrupted");
        }
    }

    /** The outcome of a write is then unknown: the caller asks again with the same key. */
    private static Problem unanswered(Forward forward, String why) {
        LOG.warn("No answer for {}: {}", forward, why);
        return new Problem(ErrorKind.UNAVAILABLE, "UPSTREAM_UNAVAILABLE", "The service gave no usable answer", true);
    }
}
