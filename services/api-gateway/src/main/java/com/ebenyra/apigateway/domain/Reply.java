package com.ebenyra.apigateway.domain;

/** What a service behind the gateway answered. */
public record Reply(int status, String contentType, byte[] body) {
    public Reply {
        body = body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
