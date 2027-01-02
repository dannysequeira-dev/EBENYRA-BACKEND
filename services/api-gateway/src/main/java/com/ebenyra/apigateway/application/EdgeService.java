package com.ebenyra.apigateway.application;

import com.ebenyra.apigateway.application.port.Authority;
import com.ebenyra.apigateway.application.port.Upstreams;
import com.ebenyra.apigateway.domain.EdgeOperation;
import com.ebenyra.apigateway.domain.EdgeOperations;
import com.ebenyra.apigateway.domain.Reply;
import com.ebenyra.apigateway.domain.RequestedScope;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import java.util.LinkedHashMap;
import java.util.Map;

/** What the gateway does for a person: places, the exchange with S02, and the call of the owner or of S02. */
public final class EdgeService {

    /** The book of a host, or the refusal of S02. */
    public record Book(RequestedScope scope, Reply refusal) {}

    /** A request of a person to an owner, already read and bound. The handle is never written anywhere. */
    public record Delegation(
            EdgeOperation operation,
            String path,
            String query,
            byte[] body,
            String handle,
            String host,
            RequestedScope scope,
            String operationKey,
            String requestHash) {
        public Delegation {
            body = body == null ? null : body.clone();
        }

        @Override
        public byte[] body() {
            return body == null ? null : body.clone();
        }

        @Override
        public String toString() {
            return operation.method() + " " + path;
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

    /** @param refused S02 refused; the reply is its answer and no owner was called */
    public record Outcome(Reply reply, boolean refused) {}

    private final GatewayService gateway;
    private final EdgeExchange exchange;
    private final Upstreams identity;
    private final Upstreams owners;
    private final Map<String, String> tokens;
    private final GatewayService.ScopeLimits scopes;

    public EdgeService(
            GatewayService gateway,
            EdgeExchange exchange,
            Upstreams identity,
            Upstreams owners,
            Map<String, String> tokens,
            GatewayService.ScopeLimits scopes) {
        this.gateway = gateway;
        this.exchange = exchange;
        this.identity = identity;
        this.owners = owners;
        this.tokens = Map.copyOf(tokens);
        this.scopes = scopes;
    }

    /** The place of a request before S02 has said who it is. */
    private static final int MOST_ACCEPTED = 20_000;

    /** Digests of the handles that S02 has accepted, the least recently used forgotten first. */
    private final Map<String, Boolean> accepted = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MOST_ACCEPTED;
        }
    };

    public synchronized boolean accepted(String handle) {
        return handle != null && accepted.get(Digests.sha256Hex(handle)) != null;
    }

    /** S02 answered for this session, or said that it is none. */
    public synchronized void judged(String handle, boolean valid) {
        if (handle == null) {
            return;
        }
        String digest = Digests.sha256Hex(handle);
        if (valid) {
            accepted.put(digest, Boolean.TRUE);
        } else {
            accepted.remove(digest);
        }
    }

    public GatewayService.Permit admit(String source, boolean staff, boolean unproven) {
        return gateway.admitSource(source, staff, unproven);
    }

    public Book book(String host) {
        Authority.Host found = exchange.host(host);
        return found.refusal() != null
                ? new Book(null, found.refusal())
                : new Book(RequestedScope.book(found.tenantId(), found.bookId()), null);
    }

    public Outcome delegate(Delegation request) {
        EdgeOperation operation = request.operation();
        RequestedScope scope = request.scope();
        var answer = exchange.context(new Authority.Question(
                request.handle(),
                request.host(),
                operation.upstream(),
                operation.required(),
                operation.optional(),
                scope,
                operation.write(),
                operation.operation(),
                request.operationKey(),
                request.requestHash()));
        if (answer.refusal() != null) {
            return new Outcome(answer.refusal(), true);
        }
        try (var _ = gateway.admitPerson(
                // Visitors without a session are not one person.
                request.handle() == null ? null : answer.principal(),
                scope.tenantId() == null ? null : scope.tenantId().toString(),
                scope.bookId() == null ? null : scope.bookId().toString(),
                operation.upstream(),
                scopes)) {
            return new Outcome(
                    owners.send(new Upstreams.Forward(
                            operation.upstream(),
                            operation.method(),
                            request.path(),
                            request.query(),
                            token(operation.upstream()),
                            request.body(),
                            answer.context())),
                    false);
        }
    }

    /** A route that S02 serves itself. No answer of S02 means that authority cannot be confirmed. */
    public Reply identity(String path, byte[] body) {
        try {
            return identity.send(new Upstreams.Forward(
                    EdgeOperations.IDENTITY, "POST", path, null, token(EdgeOperations.IDENTITY), body));
        } catch (Problem unanswered) {
            throw new Problem(
                    ErrorKind.UNAVAILABLE,
                    "AUTHORITY_UNAVAILABLE",
                    "Authority cannot be confirmed; try again shortly",
                    true);
        }
    }

    /** Before a sign-out or a change of the session is sent: nothing that it held is used again. */
    public void forget(String handle) {
        exchange.forget(handle);
    }

    public boolean changed(String handle) {
        return exchange.changed(handle);
    }

    private String token(String upstream) {
        String token = tokens.get(upstream);
        if (token == null) {
            throw new Problem(ErrorKind.UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "The service is not configured", true);
        }
        return token;
    }
}
