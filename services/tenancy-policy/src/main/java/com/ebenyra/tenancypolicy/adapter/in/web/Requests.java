package com.ebenyra.tenancypolicy.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.delegatedcontext.ContextScope;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.Answer;
import com.ebenyra.tenancypolicy.application.Command;
import com.ebenyra.tenancypolicy.application.Workload;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** What every handler does with a caller, a request and an answer. */
final class Requests {

    private Requests() {}

    /**
     * The person of a verified context. A caller without one is a workload acting for itself, which takes no human
     * route; the permissions are those of the context, already cut to the ceiling of the workload that carried it.
     */
    static Principal principal(Caller caller, DelegatedContext context) {
        if (context == null || context.principalKind() != DelegatedContext.PrincipalKind.STAFF) {
            throw Problem.forbidden();
        }
        Principal.Origin origin = new Principal.Origin(caller.name(), context.decisionId(), context.grantVersion());
        return switch (context.scope()) {
            case ContextScope.Platform platform ->
                new Principal(context.subject(), caller.permissions(), Principal.Kind.PLATFORM, null, null, origin);
            case ContextScope.Tenant tenant ->
                new Principal(
                        context.subject(),
                        caller.permissions(),
                        Principal.Kind.TENANT,
                        tenant.tenantId(),
                        null,
                        origin);
            case ContextScope.Book book ->
                new Principal(
                        context.subject(),
                        caller.permissions(),
                        Principal.Kind.BOOK,
                        book.tenantId(),
                        book.bookId(),
                        origin);
        };
    }

    static Command command(Caller caller, DelegatedContext context, String idempotencyKey, String reason) {
        return new Command(principal(caller, context), idempotencyKey, reason);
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
