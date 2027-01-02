package com.ebenyra.playeraccount.adapter.in.web;

import static com.ebenyra.playeraccount.adapter.in.web.Requests.required;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.respond;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.staff;

import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.playeraccount.application.Answer;
import com.ebenyra.playeraccount.application.Command;
import com.ebenyra.playeraccount.application.StaffService;
import com.ebenyra.playeraccount.domain.Account;
import com.ebenyra.playeraccount.domain.Principal;
import com.ebenyra.playeraccount.domain.Restriction;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What one member of staff does alone. Identifiers of a request are claims that the context must cover. */
@RestController
@RequestMapping("/internal/v1/player-accounts")
public class StaffController {

    public record Reveal(String idempotencyKey, String reason, String field) {}

    public record Profile(String idempotencyKey, String reason, Map<String, String> fields) {
        public Profile {
            fields = fields == null ? null : Map.copyOf(fields);
        }
    }

    public record Restrict(
            String idempotencyKey,
            String reason,
            Restriction.Level restrictionClass,
            Set<String> operations,
            String reasonCode) {
        public Restrict {
            operations = operations == null ? null : Set.copyOf(operations);
        }
    }

    public record OpenCase(String idempotencyKey, String reason, UUID accountId, String reasonCode) {}

    public record CaseRestriction(
            String idempotencyKey, String reason, Restriction.Level restrictionClass, String reasonCode) {}

    private final StaffService accounts;

    public StaffController(StaffService accounts) {
        this.accounts = accounts;
    }

    @GetMapping
    public Map<String, Object> search(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestParam(required = false) Long number,
            @RequestParam(required = false) Account.State state,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "20") int limit) {
        Principal actor = staff(caller, context);
        context.scope().requireBook(actor.tenantId(), actor.bookId());
        return accounts.search(actor, number, state, after, limit);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return accounts.get(actor, id);
    }

    @GetMapping("/{id}/other-accounts")
    public Map<String, Object> otherAccounts(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id) {
        Principal actor = staff(caller, context);
        context.scope().requireTenant(actor.tenantId());
        return accounts.otherAccounts(actor, id);
    }

    @PostMapping("/{id}/reveal")
    public Map<String, String> reveal(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Reveal request) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return accounts.reveal(new Command(actor, request.idempotencyKey(), request.reason()), id, request.field());
    }

    @PostMapping("/{id}/profile")
    public ResponseEntity<Map<String, String>> profile(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Profile request) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return respond(
                accounts.profile(new Command(actor, request.idempotencyKey(), request.reason()), id, request.fields()));
    }

    @PostMapping("/{id}/restrictions")
    public ResponseEntity<Map<String, String>> restrict(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Restrict request) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return respond(restrict(
                new Command(actor, request.idempotencyKey(), request.reason()),
                id,
                Restriction.Kind.RESTRICTION,
                request));
    }

    @PostMapping("/{id}/suspension")
    public ResponseEntity<Map<String, String>> suspend(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Restrict request) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return respond(restrict(
                new Command(actor, request.idempotencyKey(), request.reason()),
                id,
                Restriction.Kind.SUSPENSION,
                request));
    }

    private Answer restrict(Command command, UUID id, Restriction.Kind kind, Restrict request) {
        return accounts.restrict(
                command, id, kind, request.restrictionClass(), request.operations(), request.reasonCode());
    }

    @PostMapping("/cases")
    public ResponseEntity<Map<String, String>> openCase(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody OpenCase request) {
        Principal actor = staff(caller, context);
        context.scope().requireTenant(actor.tenantId());
        return respond(accounts.openCase(
                new Command(actor, request.idempotencyKey(), request.reason()),
                required(request.accountId(), "accountId"),
                request.reasonCode()));
    }

    @GetMapping("/cases/{caseId}")
    public Map<String, Object> protectiveCase(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID caseId) {
        Principal actor = staff(caller, context);
        context.scope().requireTenant(actor.tenantId());
        return accounts.protectiveCase(actor, caseId);
    }

    @PostMapping("/cases/{caseId}/accounts/{accountId}/restriction")
    public ResponseEntity<Map<String, String>> restrictCaseAccount(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID caseId,
            @PathVariable UUID accountId,
            @RequestBody CaseRestriction request) {
        Principal actor = staff(caller, context);
        if (actor.bookId() == null) {
            context.scope().requireTenant(actor.tenantId());
        } else {
            context.scope().requireBook(actor.tenantId(), actor.bookId());
        }
        return respond(accounts.restrictCaseAccount(
                new Command(actor, request.idempotencyKey(), request.reason()),
                caseId,
                accountId,
                request.restrictionClass(),
                request.reasonCode()));
    }

    @GetMapping("/protective-requests")
    public Map<String, Object> protectiveRequests(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(value = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context) {
        Principal actor = staff(caller, context);
        context.scope().requireTenant(actor.tenantId());
        return accounts.protectiveRequests(actor);
    }
}
