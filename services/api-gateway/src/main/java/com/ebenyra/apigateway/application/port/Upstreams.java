package com.ebenyra.apigateway.application.port;

import com.ebenyra.apigateway.domain.Reply;

/** The services behind the gateway. A failure to get an answer is thrown. */
public interface Upstreams {

    /**
     * @param token the caller's own bearer token on a legacy route, else the gateway's credential for the service
     * @param context the delegated context of a person, or null
     * @param query the query as received, or null
     */
    record Forward(
            String upstream, String method, String path, String query, String token, byte[] body, String context) {
        public Forward(String upstream, String method, String path, String query, String token, byte[] body) {
            this(upstream, method, path, query, token, body, null);
        }

        public Forward {
            body = body == null ? new byte[0] : body.clone();
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        /** The token is never written anywhere. */
        @Override
        public String toString() {
            return method + " " + upstream + path;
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

    Reply send(Forward forward);
}
