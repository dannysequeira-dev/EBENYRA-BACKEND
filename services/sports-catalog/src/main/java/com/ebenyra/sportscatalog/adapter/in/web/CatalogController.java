package com.ebenyra.sportscatalog.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.sportscatalog.application.CatalogService;
import com.ebenyra.sportscatalog.domain.CatalogKind;
import com.ebenyra.sportscatalog.domain.Definition;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Internal API of the catalog. The tenant and book of a request are claims that the credential must cover. */
@RestController
@RequestMapping("/internal/v1/catalog/{collection}")
public class CatalogController {

    private static final String READ = "catalog:read";
    private static final String WRITE = "catalog:write";

    private final CatalogService service;
    private final JsonMapper json;

    public CatalogController(CatalogService service, JsonMapper json) {
        this.service = service;
        this.json = json;
    }

    public record CreateRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            UUID parentId,
            String code,
            String name,
            JsonNode definition) {}

    public record ReviseRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            Integer expectedRevision,
            String name,
            JsonNode definition) {}

    public record ActivateRequest(UUID tenantId, UUID bookId, String idempotencyKey, String reason) {}

    public record ArchiveRequest(
            UUID tenantId, UUID bookId, String idempotencyKey, String reason, Integer expectedRevision) {}

    @PostMapping
    public CatalogService.Snapshot create(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @RequestBody CreateRequest request) {
        CatalogKind kind = kind(collection);
        return service.create(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind,
                request.parentId(),
                request.code(),
                request.name(),
                definition(kind, request.definition()));
    }

    @PostMapping("/{id}/revisions")
    public CatalogService.Snapshot revise(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody ReviseRequest request) {
        CatalogKind kind = kind(collection);
        return service.revise(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind,
                id,
                expected(request.expectedRevision()),
                request.name(),
                definition(kind, request.definition()));
    }

    @PostMapping("/{id}/revisions/{revision}/activation")
    public CatalogService.Snapshot activate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @PathVariable int revision,
            @RequestBody ActivateRequest request) {
        return service.activate(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind(collection),
                id,
                revision);
    }

    @PostMapping("/{id}/archive")
    public CatalogService.Snapshot archive(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody ArchiveRequest request) {
        return service.archive(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind(collection),
                id,
                expected(request.expectedRevision()));
    }

    @GetMapping("/{id}")
    public CatalogService.Snapshot get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) Integer revision) {
        caller.require(READ);
        return service.get(caller.scope(tenantId, bookId).tenantId(), kind(collection), id, revision);
    }

    @GetMapping
    public CatalogService.Page list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) UUID parentId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        caller.require(READ);
        return service.list(caller.scope(tenantId, bookId).tenantId(), kind(collection), parentId, after, limit);
    }

    private static CatalogService.Command command(
            Caller caller, UUID tenantId, UUID bookId, String key, String reason) {
        caller.require(WRITE);
        return new CatalogService.Command(caller.scope(tenantId, bookId).tenantId(), caller.name(), key, reason);
    }

    private static CatalogKind kind(String collection) {
        return switch (collection) {
            case "sports" -> CatalogKind.SPORT;
            case "competitions" -> CatalogKind.COMPETITION;
            case "seasons" -> CatalogKind.SEASON;
            case "participants" -> CatalogKind.PARTICIPANT;
            default -> throw Problem.notFound();
        };
    }

    private static int expected(Integer revision) {
        if (revision == null) {
            throw Problem.invalid("INVALID_REQUEST", "expectedRevision is required");
        }
        return revision;
    }

    /** The shape of a definition follows the collection that the path names. */
    private Definition definition(CatalogKind kind, JsonNode node) {
        if (node == null || !node.isObject()) {
            throw Problem.invalid("INVALID_DEFINITION", "A definition object is required");
        }
        Class<? extends Definition> shape = switch (kind) {
            case SPORT -> Definition.Sport.class;
            case COMPETITION -> Definition.Competition.class;
            case SEASON -> Definition.Season.class;
            case PARTICIPANT -> Definition.Participant.class;
        };
        try {
            return json.treeToValue(node, shape);
        } catch (JacksonException malformed) {
            throw Problem.invalid("INVALID_DEFINITION", "The definition is malformed");
        }
    }
}
