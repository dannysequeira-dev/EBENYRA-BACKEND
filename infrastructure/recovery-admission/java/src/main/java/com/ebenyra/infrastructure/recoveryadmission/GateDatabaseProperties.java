package com.ebenyra.infrastructure.recoveryadmission;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The connection of the only runtime role that may move the recovery gate. It is a pool of its own, apart from the
 * runtime pool of the service, so that SQL run through the runtime pool can never change the gate. There is no
 * default and no fallback: without a url, a user and a password the service does not start, and a user that is the
 * runtime role is refused.
 *
 * @param url JDBC url of the database of the service
 * @param username the gate role of the service, for example {@code wallet_gate}
 * @param password the credential of that role, from deployment configuration
 * @param maxPoolSize connections of the pool, by default 2 (0 states the default)
 */
@ConfigurationProperties("ebenyra.gate-db")
public record GateDatabaseProperties(String url, String username, String password, int maxPoolSize) {

    public GateDatabaseProperties {
        maxPoolSize = maxPoolSize == 0 ? 2 : maxPoolSize;
        if (maxPoolSize < 0 || maxPoolSize > 5) {
            throw new IllegalStateException("The pool of the gate role holds one to five connections");
        }
    }

    /** The gate credential is never written to a log. */
    @Override
    public String toString() {
        return "GateDatabaseProperties[url=" + url + ", username=" + username + ", password=****]";
    }
}
