package com.ebenyra.common.recoverytrust;

import java.time.Duration;

/**
 * The longest database transaction that the financial services allow themselves. The services
 * enforce it with {@code transaction_timeout} on the database role and on their connections. The
 * control plane waits for it before it declares the services fenced, so it must wait for at least this
 * long: a configured value below it would declare the fence while a transaction can still commit.
 */
public final class FenceTimeouts {

    /** The value that the services enforce. */
    public static final Duration SERVICE_TRANSACTION_TIMEOUT = Duration.ofSeconds(5);

    private FenceTimeouts() {}
}
