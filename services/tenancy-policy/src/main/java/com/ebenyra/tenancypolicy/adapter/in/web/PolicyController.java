package com.ebenyra.tenancypolicy.adapter.in.web;

import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.command;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.principal;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.required;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.respond;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.ChangeService;
import com.ebenyra.tenancypolicy.application.DomainService;
import com.ebenyra.tenancypolicy.application.PolicyService;
import com.ebenyra.tenancypolicy.domain.BundleRef;
import com.ebenyra.tenancypolicy.domain.ChangeRequest;
import com.ebenyra.tenancypolicy.domain.EffectivePolicy;
import com.ebenyra.tenancypolicy.domain.Principal;
import java.net.IDN;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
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

/** Policies, domains and the decisions of a second person. */
@RestController
@RequestMapping("/internal/v1/tenancy")
public class PolicyController {

    private final PolicyService policies;
    private final DomainService domains;
    private final ChangeService changes;

    public PolicyController(PolicyService policies, DomainService domains, ChangeService changes) {
        this.policies = policies;
        this.domains = domains;
        this.changes = changes;
    }

    public record Version(String idempotencyKey, String reason, UUID tenantId, Map<String, String> values) {
        public Version {
            values = values == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }

    public record Submission(String idempotencyKey, String reason, UUID tenantId, Instant effectiveFrom) {}

    public record Withdrawal(String idempotencyKey, String reason, UUID tenantId) {}

    public record Bind(String idempotencyKey, String reason, UUID tenantId, UUID domainId, String host, UUID brandId) {}

    public record DomainCommand(String idempotencyKey, String reason, UUID tenantId) {}

    public record Decision(String idempotencyKey, String reason, String digest, String decision) {}

    @PostMapping("/policies/{bundle}/versions")
    public ResponseEntity<Map<String, String>> version(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable String bundle,
            @RequestBody Version request) {
        Principal actor = principal(caller, context);
        BundleRef level = BundleRef.parse(bundle);
        switch (level.level()) {
            case PLATFORM, JURISDICTION -> context.scope().requirePlatform();
            case TENANT, OPERATOR -> context.scope().requireTenant(request.tenantId());
            case BOOK -> context.scope().requireBook(request.tenantId(), UUID.fromString(level.reference()));
            // The service compares the book of the brand with this one.
            case BRAND -> context.scope().requireBook(request.tenantId(), actor.bookId());
            default -> throw Problem.forbidden();
        }
        return respond(policies.createVersion(
                command(caller, context, request.idempotencyKey(), request.reason()),
                bundle,
                request.tenantId(),
                request.values()));
    }

    @PostMapping("/policies/{bundle}/versions/{number}/submission")
    public ResponseEntity<Map<String, String>> submission(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable String bundle,
            @PathVariable int number,
            @RequestBody Submission request) {
        Principal actor = principal(caller, context);
        BundleRef level = BundleRef.parse(bundle);
        switch (level.level()) {
            case PLATFORM, JURISDICTION -> context.scope().requirePlatform();
            case TENANT, OPERATOR -> context.scope().requireTenant(request.tenantId());
            case BOOK -> context.scope().requireBook(request.tenantId(), UUID.fromString(level.reference()));
            // The service compares the book of the brand with this one.
            case BRAND -> context.scope().requireBook(request.tenantId(), actor.bookId());
            default -> throw Problem.forbidden();
        }
        return respond(policies.submit(
                command(caller, context, request.idempotencyKey(), request.reason()),
                bundle,
                request.tenantId(),
                number,
                request.effectiveFrom()));
    }

    @PostMapping("/policies/{bundle}/versions/{number}/withdrawal")
    public ResponseEntity<Map<String, String>> withdrawal(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable String bundle,
            @PathVariable int number,
            @RequestBody Withdrawal request) {
        Principal actor = principal(caller, context);
        BundleRef level = BundleRef.parse(bundle);
        switch (level.level()) {
            case PLATFORM, JURISDICTION -> context.scope().requirePlatform();
            case TENANT, OPERATOR -> context.scope().requireTenant(request.tenantId());
            case BOOK -> context.scope().requireBook(request.tenantId(), UUID.fromString(level.reference()));
            // The service compares the book of the brand with this one.
            case BRAND -> context.scope().requireBook(request.tenantId(), actor.bookId());
            default -> throw Problem.forbidden();
        }
        return respond(policies.withdraw(
                command(caller, context, request.idempotencyKey(), request.reason()),
                bundle,
                request.tenantId(),
                number));
    }

    @GetMapping("/policies/effective")
    public EffectivePolicy effective(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID brandId,
            @RequestParam(required = false) String at) {
        principal(caller, context);
        context.scope().requireBook(tenantId, bookId);
        Instant instant = null;
        if (at != null) {
            try {
                instant = Instant.parse(at);
            } catch (java.time.DateTimeException malformed) {
                throw Problem.invalid("INVALID_REQUEST", "at is not an instant");
            }
        }
        return policies.effective(principal(caller, context), tenantId, bookId, brandId, instant);
    }

    @PostMapping("/domains")
    public ResponseEntity<Map<String, String>> bind(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody Bind request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(domains.bind(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                required(request.domainId(), "domainId"),
                ascii(request.host()),
                request.brandId()));
    }

    @PostMapping("/domains/{id}/proof")
    public ResponseEntity<Map<String, String>> proof(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody DomainCommand request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(domains.prove(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id));
    }

    @PostMapping("/domains/{id}/release")
    public ResponseEntity<Map<String, String>> release(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody DomainCommand request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(domains.requestRelease(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id));
    }

    @GetMapping("/changes/{id}")
    public ChangeRequest change(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id) {
        Principal actor = principal(caller, context);
        ChangeService.Needed needed = changes.scopeOf(actor, id);
        switch (needed.kind()) {
            case PLATFORM -> context.scope().requirePlatform();
            case TENANT -> context.scope().requireTenant(needed.tenantId());
            case BOOK -> context.scope().requireBook(needed.tenantId(), needed.bookId());
            default -> throw Problem.forbidden();
        }
        return changes.get(principal(caller, context), id);
    }

    @PostMapping("/changes/{id}/decision")
    public ResponseEntity<Map<String, String>> decision(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Decision request) {
        Principal actor = principal(caller, context);
        ChangeService.Needed needed = changes.scopeOf(actor, id);
        switch (needed.kind()) {
            case PLATFORM -> context.scope().requirePlatform();
            case TENANT -> context.scope().requireTenant(needed.tenantId());
            case BOOK -> context.scope().requireBook(needed.tenantId(), needed.bookId());
            default -> throw Problem.forbidden();
        }
        boolean approve = "APPROVE".equals(request.decision());
        if (!approve && !"REJECT".equals(request.decision())) {
            throw Problem.invalid("INVALID_REQUEST", "decision is APPROVE or REJECT");
        }
        return respond(changes.decide(
                command(caller, context, request.idempotencyKey(), request.reason()), id, request.digest(), approve));
    }

    /** A host in its ASCII form; what has none is refused. */
    private static String ascii(String host) {
        if (host == null || host.length() > 253) {
            throw Problem.invalid("INVALID_HOST", "The host name cannot be bound");
        }
        try {
            return IDN.toASCII(host);
        } catch (IllegalArgumentException refused) {
            throw Problem.invalid("INVALID_HOST", "The host name cannot be bound");
        }
    }
}
