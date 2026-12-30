package com.ebenyra.tenancypolicy.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.Answer;
import com.ebenyra.tenancypolicy.application.Command;
import com.ebenyra.tenancypolicy.application.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** What every handler does with a caller, a request and an answer. */
final class Requests {

    private Requests() {}

    static Principal principal(Caller caller) {
        return new Principal(caller.name(), caller.permissions(), caller.scopes());
    }

    static Command command(Caller caller, String idempotencyKey, String reason) {
        return new Command(principal(caller), idempotencyKey, reason);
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
