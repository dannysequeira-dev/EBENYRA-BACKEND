package com.ebenyra.tenancypolicy.adapter.in.web;

import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.command;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.principal;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.required;
import static com.ebenyra.tenancypolicy.adapter.in.web.Requests.respond;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.delegatedcontext.DelegatedContext;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tenancypolicy.application.BookService;
import com.ebenyra.tenancypolicy.application.OrganizationService;
import com.ebenyra.tenancypolicy.domain.PartyState;
import com.ebenyra.tenancypolicy.domain.TenantState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tenants, operators, books and brands. The identifiers of a request are claims that the credential must cover. */
@RestController
@RequestMapping("/internal/v1/tenancy")
public class OrganizationController {

    private final OrganizationService organization;
    private final BookService books;

    public OrganizationController(OrganizationService organization, BookService books) {
        this.organization = organization;
        this.books = books;
    }

    public record CreateTenant(String idempotencyKey, String reason, UUID tenantId, String name) {}

    public record TenantStateRequest(String idempotencyKey, String reason, TenantState state, Long expectedVersion) {}

    public record CreateOperator(String idempotencyKey, String reason, UUID tenantId, UUID operatorId, String name) {}

    public record OperatorStateRequest(
            String idempotencyKey, String reason, UUID tenantId, PartyState state, Long expectedVersion) {}

    public record CreatePool(String idempotencyKey, String reason, UUID tenantId, UUID capitalPoolId, String name) {}

    public record CreateBook(String idempotencyKey, String reason, UUID tenantId, UUID bookId, String name) {}

    public record CreateBrand(String idempotencyKey, String reason, UUID tenantId, UUID brandId, String name) {}

    public record AssignOperator(
            String idempotencyKey, String reason, UUID tenantId, UUID operatorId, Long expectedVersion) {}

    public record BindJurisdiction(
            String idempotencyKey, String reason, UUID tenantId, String jurisdiction, Long expectedVersion) {}

    public record DeclareProducts(
            String idempotencyKey, String reason, UUID tenantId, Map<String, Boolean> products, Long expectedVersion) {
        public DeclareProducts {
            // A null value is kept for the service to refuse.
            products = products == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(products));
        }
    }

    public record AssignRealm(
            String idempotencyKey, String reason, UUID tenantId, UUID realmId, Long expectedVersion) {}

    public record Rollout(
            String idempotencyKey,
            String reason,
            UUID tenantId,
            String configurationRevision,
            List<String> servicesProbed) {
        public Rollout {
            servicesProbed =
                    servicesProbed == null ? null : Collections.unmodifiableList(new ArrayList<>(servicesProbed));
        }
    }

    public record Versioned(String idempotencyKey, String reason, UUID tenantId, Long expectedVersion) {}

    public record Suspension(String idempotencyKey, String reason, UUID tenantId) {}

    @PostMapping("/tenants")
    public ResponseEntity<Map<String, String>> createTenant(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody CreateTenant request) {
        principal(caller, context);
        context.scope().requirePlatform();
        return respond(organization.createTenant(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                request.name()));
    }

    @PostMapping("/tenants/{id}/state")
    public ResponseEntity<Map<String, String>> tenantState(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody TenantStateRequest request) {
        principal(caller, context);
        context.scope().requirePlatform();
        return respond(organization.tenantState(
                command(caller, context, request.idempotencyKey(), request.reason()),
                id,
                request.state(),
                request.expectedVersion()));
    }

    @PostMapping("/operators")
    public ResponseEntity<Map<String, String>> createOperator(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody CreateOperator request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(organization.createOperator(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                required(request.operatorId(), "operatorId"),
                request.name()));
    }

    @PostMapping("/operators/{id}/state")
    public ResponseEntity<Map<String, String>> operatorState(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody OperatorStateRequest request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(organization.operatorState(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.state(),
                request.expectedVersion()));
    }

    @PostMapping("/capital-pools")
    public ResponseEntity<Map<String, String>> createPool(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody CreatePool request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(organization.createCapitalPool(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                required(request.capitalPoolId(), "capitalPoolId"),
                request.name()));
    }

    @PostMapping("/books")
    public ResponseEntity<Map<String, String>> createBook(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @RequestBody CreateBook request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(organization.createBook(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                required(request.bookId(), "bookId"),
                request.name()));
    }

    @PostMapping("/books/{id}/brands")
    public ResponseEntity<Map<String, String>> createBrand(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody CreateBrand request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(organization.createBrand(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                required(request.brandId(), "brandId"),
                request.name()));
    }

    @PostMapping("/books/{id}/operator")
    public ResponseEntity<Map<String, String>> operator(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody AssignOperator request) {
        principal(caller, context);
        context.scope().requireTenant(required(request.tenantId(), "tenantId"));
        return respond(books.requestOperator(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.operatorId(),
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/jurisdiction")
    public ResponseEntity<Map<String, String>> jurisdiction(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody BindJurisdiction request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        if (request.jurisdiction() == null) {
            throw Problem.invalid("INVALID_REQUEST", "jurisdiction is required");
        }
        return respond(books.requestJurisdiction(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.jurisdiction(),
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/products")
    public ResponseEntity<Map<String, String>> products(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody DeclareProducts request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(books.requestProducts(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.products(),
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/realm")
    public ResponseEntity<Map<String, String>> realm(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody AssignRealm request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(books.requestRealm(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.realmId(),
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/scope-rollouts")
    public ResponseEntity<Map<String, String>> rollout(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Rollout request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(organization.attestRollout(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.configurationRevision(),
                request.servicesProbed()));
    }

    @PostMapping("/books/{id}/activation")
    public ResponseEntity<Map<String, String>> activation(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Versioned request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(books.requestActivation(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/closure")
    public ResponseEntity<Map<String, String>> closure(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Versioned request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(books.requestClosure(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id,
                request.expectedVersion()));
    }

    @PostMapping("/books/{id}/suspension")
    public ResponseEntity<Map<String, String>> suspension(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestAttribute(name = DelegatedContext.ATTRIBUTE, required = false) DelegatedContext context,
            @PathVariable UUID id,
            @RequestBody Suspension request) {
        principal(caller, context);
        context.scope().requireBook(required(request.tenantId(), "tenantId"), id);
        return respond(organization.suspendBook(
                command(caller, context, request.idempotencyKey(), request.reason()),
                required(request.tenantId(), "tenantId"),
                id));
    }
}
