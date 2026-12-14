package com.ebenyra.infrastructure.platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.env.Environment;

/** Enforces transport security for the service port and for every outbound workload call. */
public final class TransportPolicy {

    private static final Logger LOG = LoggerFactory.getLogger(TransportPolicy.class);

    private final boolean insecureAllowed;
    private final Supplier<SSLContext> clientContext;

    public TransportPolicy(TransportProperties properties, Environment environment, SslBundles bundles) {
        this.insecureAllowed = properties.insecureAllowed();
        this.clientContext = clientContext(properties.clientBundle(), bundles);
        if (insecureAllowed) {
            LOG.warn("Plain HTTP is allowed. This is only acceptable in an isolated local sandbox.");
        } else if (!serverUsesTls(environment)) {
            throw new IllegalStateException("The service port needs TLS (server.ssl.*). Plain HTTP must be allowed"
                    + " explicitly with ebenyra.transport.insecure-allowed, for local sandboxes only");
        }
    }

    /** Resolved at startup, so that a missing or unreadable bundle stops the service. */
    private static Supplier<SSLContext> clientContext(String name, SslBundles bundles) {
        if (name == null || name.isBlank()) {
            return null;
        }
        SSLContext context = bundles.getBundle(name).createSslContext();
        return () -> context;
    }

    private static boolean serverUsesTls(Environment environment) {
        boolean enabled = environment.getProperty("server.ssl.enabled", Boolean.class, true);
        return enabled
                && (environment.containsProperty("server.ssl.bundle")
                        || environment.containsProperty("server.ssl.key-store")
                        || environment.containsProperty("server.ssl.certificate"));
    }

    /** Refuses a plain-HTTP destination, so a credential is never sent in clear text by mistake. */
    public void requireSecureTarget(URI target) {
        if (!insecureAllowed && !"https".equalsIgnoreCase(target.getScheme())) {
            throw new IllegalStateException("The destination " + target.getHost() + " must use https");
        }
    }

    public HttpClient.Builder configure(HttpClient.Builder builder) {
        if (clientContext != null) {
            builder.sslContext(clientContext.get());
        }
        return builder;
    }
}
