package com.ebenyra.marketcatalog.application.rest.controllers;

import static com.ebenyra.marketcatalog.application.rest.controllers.RequestParameters.stated;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketcatalog.domain.service.dto.command.CommandContext;
import com.ebenyra.marketcatalog.domain.service.dto.command.CreateMarket;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketHistory;
import com.ebenyra.marketcatalog.domain.service.dto.response.MarketView;
import com.ebenyra.marketcatalog.domain.service.dto.response.Page;
import com.ebenyra.marketcatalog.domain.service.policies.MarketPermissions;
import com.ebenyra.marketcatalog.domain.service.ports.input.service.MarketService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** Internal operator API of markets. A market here is a definition: nothing offers or prices it. */
@RestController
@RequestMapping("/internal/v1/markets")
public class MarketController {

    private final MarketService markets;

    public MarketController(MarketService markets) {
        this.markets = markets;
    }

    /** The value of a specifier is a JSON string, so that no number loses its exact form on the way. */
    public record SpecifierRequest(String name, JsonNode value) {}

    public record CreateRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            UUID eventId,
            UUID templateId,
            String periodCode,
            List<SpecifierRequest> specifiers,
            List<CreateMarket.Selection> selections,
            boolean define) {
        public CreateRequest {
            specifiers = specifiers == null ? List.of() : List.copyOf(specifiers);
            selections = selections == null ? List.of() : List.copyOf(selections);
        }
    }

    public record ChangeRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            Integer expectedRevision,
            List<CreateMarket.Selection> selections) {
        public ChangeRequest {
            selections = selections == null ? List.of() : List.copyOf(selections);
        }
    }

    @PostMapping
    public MarketView create(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody CreateRequest request) {
        // Creating needs its own permission or the right to write; every other change needs the right to write.
        String permission = caller.has(MarketPermissions.CREATE) ? MarketPermissions.CREATE : MarketPermissions.WRITE;
        CommandContext context = context(
                caller, permission, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        return markets.create(
                context,
                new CreateMarket(
                        request.eventId(),
                        request.templateId(),
                        request.periodCode(),
                        request.specifiers().stream()
                                .map(MarketController::specifier)
                                .toList(),
                        request.selections(),
                        request.define()));
    }

    @PostMapping("/{id}/selections")
    public MarketView select(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody ChangeRequest request) {
        return markets.select(context(caller, request), id, request.expectedRevision(), request.selections());
    }

    @PostMapping("/{id}/definition")
    public MarketView define(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody ChangeRequest request) {
        return markets.define(context(caller, request), id, request.expectedRevision());
    }

    @PostMapping("/{id}/archive")
    public MarketView archive(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody ChangeRequest request) {
        return markets.archive(context(caller, request), id, request.expectedRevision());
    }

    @GetMapping("/{id}")
    public MarketView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        return markets.get(readable(caller, tenantId, bookId), id);
    }

    @GetMapping("/{id}/history")
    public MarketHistory history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "0") int after,
            @RequestParam(defaultValue = "50") int limit) {
        return markets.history(readable(caller, tenantId, bookId), id, after, limit);
    }

    @GetMapping
    public Page<MarketView> byEvent(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID eventId,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        return markets.byEvent(readable(caller, tenantId, bookId), eventId, stated(after, UUID::fromString), limit);
    }

    private static CreateMarket.Specifier specifier(SpecifierRequest request) {
        if (request.value() == null || !request.value().isString()) {
            throw Problem.invalid("INVALID_SPECIFIERS", "A specifier value is stated as a string");
        }
        return new CreateMarket.Specifier(request.name(), request.value().asString());
    }

    private static UUID readable(Caller caller, UUID tenantId, UUID bookId) {
        caller.require(MarketPermissions.READ);
        return caller.scope(tenantId, bookId).tenantId();
    }

    private static CommandContext context(Caller caller, ChangeRequest request) {
        return context(
                caller,
                MarketPermissions.WRITE,
                request.tenantId(),
                request.bookId(),
                request.idempotencyKey(),
                request.reason());
    }

    private static CommandContext context(
            Caller caller, String permission, UUID tenantId, UUID bookId, String key, String reason) {
        caller.require(permission);
        var scope = caller.scope(tenantId, bookId);
        return new CommandContext(scope.tenantId(), scope.bookId(), caller.name(), key, reason);
    }
}
