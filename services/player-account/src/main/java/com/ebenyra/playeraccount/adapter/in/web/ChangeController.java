package com.ebenyra.playeraccount.adapter.in.web;

import static com.ebenyra.playeraccount.adapter.in.web.Requests.respond;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.staff;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.playeraccount.application.ChangeService;
import com.ebenyra.playeraccount.application.Command;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** What takes two people. Each action has its own decision route, so that its permission is stated on the route. */
@RestController
@RequestMapping("/internal/v1/player-accounts")
public class ChangeController {

    public record Lifting(String idempotencyKey, String reason, UUID restrictionId) {}

    public record Request(String idempotencyKey, String reason) {}

    public record Closure(String idempotencyKey, String reason, Account.ClosedBy closedBy, String reasonCode) {}

    public record Agent(String idempotencyKey, String reason, String agentRef) {}

    public record Decision(String idempotencyKey, String reason, String digest, Boolean approve) {}

    private final ChangeService changes;

    public ChangeController(ChangeService changes) {
        this.changes = changes;
    }

    @PostMapping("/{id}/lifting")
    public ResponseEntity<Map<String, String>> lifting(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Lifting request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(changes.lifting(
                new Command(actor, request.idempotencyKey(), request.reason()), id, request.restrictionId()));
    }

    @PostMapping("/{id}/reopening")
    public ResponseEntity<Map<String, String>> reopening(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Request request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(changes.reopening(new Command(actor, request.idempotencyKey(), request.reason()), id));
    }

    @PostMapping("/{id}/closure")
    public ResponseEntity<Map<String, String>> closure(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Closure request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(changes.closure(
                new Command(actor, request.idempotencyKey(), request.reason()),
                id,
                request.closedBy(),
                request.reasonCode()));
    }

    @PostMapping("/{id}/agent")
    public ResponseEntity<Map<String, String>> agent(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Agent request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(
                changes.agent(new Command(actor, request.idempotencyKey(), request.reason()), id, request.agentRef()));
    }

    @PostMapping("/recovery-releases")
    public ResponseEntity<Map<String, String>> recoveryRelease(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Request request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return respond(changes.recoveryRelease(new Command(actor, request.idempotencyKey(), request.reason())));
    }

    @GetMapping("/changes/{id}")
    public Map<String, Object> get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return changes.view(actor, id);
    }

    @PostMapping("/lifting-changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decideLifting(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return decide(
                new Command(actor, request.idempotencyKey(), request.reason()),
                ChangeService.Action.LIFTING,
                id,
                request);
    }

    @PostMapping("/reopening-changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decideReopening(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return decide(
                new Command(actor, request.idempotencyKey(), request.reason()),
                ChangeService.Action.REOPENING,
                id,
                request);
    }

    @PostMapping("/closure-changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decideClosure(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return decide(
                new Command(actor, request.idempotencyKey(), request.reason()),
                ChangeService.Action.CLOSURE,
                id,
                request);
    }

    @PostMapping("/agent-changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decideAgent(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return decide(
                new Command(actor, request.idempotencyKey(), request.reason()),
                ChangeService.Action.AGENT,
                id,
                request);
    }

    @PostMapping("/recovery-release-changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decideRelease(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return decide(
                new Command(actor, request.idempotencyKey(), request.reason()),
                ChangeService.Action.RECOVERY_RELEASE,
                id,
                request);
    }

    private ResponseEntity<Map<String, String>> decide(
            Command command, ChangeService.Action action, UUID id, Decision request) {
        if (request.approve() == null) {
            throw Problem.invalid("INVALID_REQUEST", "approve is required");
        }
        return respond(changes.decide(command, action, id, request.digest(), request.approve()));
    }
}
