package com.ebenyra.experiencequery.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.experiencequery.application.SessionService;
import com.ebenyra.infrastructure.platform.Caller;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Sessions of live connections: a reader opens and revokes them, the live gateway redeems their tickets. */
@RestController
public class RealtimeSessionController {

    private static final Logger LOG = LoggerFactory.getLogger(RealtimeSessionController.class);

    private final SessionService sessions;

    public record Book(UUID tenantId, UUID bookId) {}

    public record Redemption(String ticket) {
        @Override
        public String toString() {
            return "Redemption";
        }
    }

    public record Redeemed(UUID sessionId, UUID tenantId, UUID bookId, Instant expiresAt) {}

    public RealtimeSessionController(SessionService sessions) {
        this.sessions = sessions;
    }

    @PostMapping("/v1/realtime/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public SessionService.Opened open(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestHeader(HttpHeaders.AUTHORIZATION) String authorization,
            @RequestBody Book book) {
        caller.require("experience:read");
        // Present and well formed, or the request would not have been authenticated.
        var scope = caller.scope(book.tenantId(), book.bookId());
        var opened = sessions.open(scope, caller.name(), authorization.substring(7));
        LOG.info("Live session {} of book {} opened by {}", opened.sessionId(), scope.bookId(), caller.name());
        return opened;
    }

    @PostMapping("/v1/realtime/sessions/{id}/revocation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @PathVariable UUID id, @RequestBody Book book) {
        caller.require("experience:read");
        sessions.revoke(id, caller.scope(book.tenantId(), book.bookId()), caller.name());
        LOG.info("Live session {} revoked by {}", id, caller.name());
    }

    @PostMapping("/internal/v1/realtime/redemptions")
    public Redeemed redeem(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Redemption redemption) {
        caller.require("stream:read");
        if (redemption.ticket() == null || redemption.ticket().length() > 128) {
            LOG.info("A malformed ticket was refused for {}", caller.name());
            throw Problem.notFound();
        }
        var session = sessions.redeem(redemption.ticket(), book -> caller.scope(book.tenantId(), book.bookId()));
        var scope = session.scope();
        LOG.info("Live session {} of book {} redeemed by {}", session.id(), scope.bookId(), caller.name());
        return new Redeemed(session.id(), scope.tenantId(), scope.bookId(), session.expiresAt());
    }
}
