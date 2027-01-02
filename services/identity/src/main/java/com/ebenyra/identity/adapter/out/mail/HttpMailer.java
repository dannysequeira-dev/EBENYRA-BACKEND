package com.ebenyra.identity.adapter.out.mail;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Mailer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

/**
 * The port to a mail service (D012-10: only a synthetic one exists). It sends on a bounded queue of its own, so that
 * the mail service changes neither the answer nor its time. Nothing about a message is logged.
 */
public final class HttpMailer implements Mailer, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(HttpMailer.class);

    private final RestClient client;
    private final ExecutorService queue;

    public HttpMailer(String url, String token) {
        if (url == null || url.isBlank()) {
            this.client = null;
            this.queue = null;
            return;
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl(URI.create(url).toString())
                .defaultHeader("Authorization", "Bearer " + token)
                .build();
        this.queue = new ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(1000));
    }

    @Override
    public void requireAvailable() {
        if (client == null) {
            throw new Problem(ErrorKind.UNAVAILABLE, "MAIL_UNAVAILABLE", "Mail cannot be sent", false);
        }
    }

    @Override
    public void send(Message message) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        if (client == null) {
            LOG.warn("No mail service is configured: a notice was not sent");
            return;
        }
        Map<String, String> body = body(message);
        try {
            queue.execute(() -> deliver(body));
        } catch (RuntimeException full) {
            LOG.warn("The mail queue is full: a message was dropped");
        }
    }

    @Override
    public boolean deliver(Message message) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("No remote call inside a transaction");
        }
        return client != null && deliver(body(message));
    }

    private static Map<String, String> body(Message message) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("recipient", message.recipient());
        body.put("kind", message.kind().name());
        if (message.host() != null) {
            body.put("host", message.host());
        }
        if (message.token() != null) {
            body.put("token", message.token());
        }
        return body;
    }

    private boolean deliver(Map<String, String> body) {
        try {
            client.post().uri("/messages").body(body).retrieve().toBodilessEntity();
            return true;
        } catch (RuntimeException failed) {
            LOG.warn("A message could not be delivered: {}", failed.getClass().getSimpleName());
            return false;
        }
    }

    @Override
    public void close() {
        if (queue != null) {
            queue.shutdown();
        }
    }
}
