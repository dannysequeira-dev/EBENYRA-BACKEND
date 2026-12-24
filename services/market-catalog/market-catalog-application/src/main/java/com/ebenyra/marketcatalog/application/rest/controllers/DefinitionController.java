package com.ebenyra.marketcatalog.application.rest.controllers;

import static com.ebenyra.marketcatalog.application.rest.controllers.RequestParameters.stated;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.DefinitionContent;
import com.ebenyra.marketcatalog.domain.service.dto.response.DefinitionView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import com.ebenyra.marketcatalog.domain.service.policies.MarketPermissions;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.DefinitionService;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Internal operator API of market types and templates. */
@RestController
@RequestMapping("/internal/v1")
public class DefinitionController {

    private final DefinitionService definitions;

    public DefinitionController(DefinitionService definitions) {
        this.definitions = definitions;
    }

    public record DefinitionRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            String code,
            Integer expectedRevision,
            String name,
            DefinitionContent content) {}

    @PostMapping("/{collection:market-types|market-templates}")
    public DefinitionView create(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @RequestBody DefinitionRequest request) {
        return definitions.create(
                context(caller, request), kind(collection), request.code(), request.name(), request.content());
    }

    @PostMapping("/{collection:market-types|market-templates}/{id}/revisions")
    public DefinitionView revise(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody DefinitionRequest request) {
        return definitions.revise(
                context(caller, request),
                kind(collection),
                id,
                request.expectedRevision(),
                request.name(),
                request.content());
    }

    @PostMapping("/{collection:market-types|market-templates}/{id}/revisions/{revision}/activation")
    public DefinitionView activate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @PathVariable int revision,
            @RequestBody DefinitionRequest request) {
        return definitions.activate(context(caller, request), kind(collection), id, revision);
    }

    @PostMapping("/{collection:market-types|market-templates}/{id}/archive")
    public DefinitionView archive(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody DefinitionRequest request) {
        return definitions.archive(context(caller, request), kind(collection), id, request.expectedRevision());
    }

    @GetMapping("/{collection:market-types|market-templates}/{id}")
    public DefinitionView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String revision) {
        return definitions.get(
                readable(caller, tenantId, bookId), kind(collection), id, stated(revision, Integer::valueOf));
    }

    @GetMapping("/market-templates")
    public Page<DefinitionView> templates(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String sportId,
            @RequestParam(required = false) String periodCode,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        if (periodCode != null && periodCode.isBlank()) {
            throw Problem.invalid("INVALID_REQUEST", "A parameter is blank or malformed");
        }
        UUID tenant = readable(caller, tenantId, bookId);
        UUID cursor = stated(after, UUID::fromString);
        // With a sport: what can be built on. Without one: every template, drafts and archived ones included.
        UUID sport = stated(sportId, UUID::fromString);
        if (sport == null) {
            if (periodCode != null) {
                throw Problem.invalid("INVALID_REQUEST", "A period is asked for together with its sport");
            }
            return definitions.list(tenant, "TEMPLATE", cursor, limit);
        }
        return definitions.templates(tenant, sport, periodCode, cursor, limit);
    }

    @GetMapping("/market-types")
    public Page<DefinitionView> types(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        return definitions.list(
                readable(caller, tenantId, bookId), "MARKET_TYPE", stated(after, UUID::fromString), limit);
    }

    private static String kind(String collection) {
        return "market-types".equals(collection) ? "MARKET_TYPE" : "TEMPLATE";
    }

    private static UUID readable(Caller caller, UUID tenantId, UUID bookId) {
        caller.require(MarketPermissions.READ);
        return caller.scope(tenantId, bookId).tenantId();
    }

    private static CommandContext context(Caller caller, DefinitionRequest request) {
        caller.require(MarketPermissions.WRITE);
        var scope = caller.scope(request.tenantId(), request.bookId());
        return new CommandContext(
                scope.tenantId(), scope.bookId(), caller.name(), request.idempotencyKey(), request.reason());
    }
}
