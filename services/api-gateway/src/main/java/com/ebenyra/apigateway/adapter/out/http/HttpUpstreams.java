package com.ebenyra.apigateway.adapter.out.http;

import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.CorrelationFilter;
import com.ebenyra.infrastructure.platform.TransportPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Calls the configured services with the caller's token. No redirect is followed and nothing is retried. */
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
            throw new IllegalStateException("No address is configured for " + forward.upstream());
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
        String correlationId = MDC.get(CorrelationFilter.MDC_KEY);
        if (correlationId != null) {
            request.header(CorrelationFilter.HEADER, correlationId);
        }
        try {
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream answer = response.body()) {
                byte[] body = answer.readNBytes(MAX_REPLY + 1);
                if (body.length > MAX_REPLY) {
                    throw unanswered(forward, "an answer beyond the bound");
                }
                return new Reply(
                        response.statusCode(),
                        response.headers().firstValue("Content-Type").orElse(null),
                        body);
            }
        } catch (IOException failed) {
            throw unanswered(forward, failed.getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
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
