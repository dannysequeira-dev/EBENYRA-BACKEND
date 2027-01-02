package com.ebenyra.playeraccount.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.delegatedcontext.ContextScope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.playeraccount.application.Answer;
import com.ebenyra.playeraccount.application.Command;
import com.ebenyra.playeraccount.application.Workload;
import com.ebenyra.playeraccount.domain.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** What every handler does with a caller, a request and an answer. */
final class Requests {

    private static final String PLAYER_REASON = "PLAYER_REQUEST";

    private Requests() {}

    /**
     * A player of a verified context, in the book of the domain where the session is. A caller without a context is a
     * workload acting for itself, which takes no human route.
     */
    static Principal player(Caller caller, DelegatedContext context) {
        if (context == null
                || context.principalKind() != DelegatedContext.PrincipalKind.PLAYER
                || !(context.scope() instanceof ContextScope.Book book)) {
            throw Problem.forbidden();
        }
        return new Principal(
                context.subject(),
                Principal.Kind.PLAYER,
                caller.permissions(),
                book.tenantId(),
                book.bookId(),
                context.accountId(),
                origin(caller, context));
    }

    /** A member of staff, in the scope of one book or of one tenant. */
    static Principal staff(Caller caller, DelegatedContext context) {
        if (context == null || context.principalKind() != DelegatedContext.PrincipalKind.STAFF) {
            throw Problem.forbidden();
        }
        return switch (context.scope()) {
            case ContextScope.Platform platform -> throw Problem.forbidden();
            case ContextScope.Tenant tenant ->
                new Principal(
                        context.subject(),
                        Principal.Kind.STAFF,
                        caller.permissions(),
                        tenant.tenantId(),
                        null,
                        null,
                        origin(caller, context));
            case ContextScope.Book book ->
                new Principal(
                        context.subject(),
                        Principal.Kind.STAFF,
                        caller.permissions(),
                        book.tenantId(),
                        book.bookId(),
                        null,
                        origin(caller, context));
        };
    }

    private static Principal.Origin origin(Caller caller, DelegatedContext context) {
        return new Principal.Origin(caller.name(), context.decisionId(), context.grantVersion());
    }

    static Command playerCommand(Principal player, String idempotencyKey) {
        return new Command(player, idempotencyKey, PLAYER_REASON);
    }

    static Workload workload(Caller caller) {
        return new Workload(caller.name(), caller.permissions(), caller.scopes());
    }

    static UUID required(UUID value, String name) {
        if (value == null) {
            throw Problem.invalid("INVALID_REQUEST", name + " is required");
        }
        return value;
    }

    /** 202 while a second person has to approve. */
    static ResponseEntity<Map<String, String>> respond(Answer answer) {
        return ResponseEntity.status(answer.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(answer.body());
    }
}
