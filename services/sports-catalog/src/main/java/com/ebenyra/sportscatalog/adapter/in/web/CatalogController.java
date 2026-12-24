package com.ebenyra.sportscatalog.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.sportscatalog.application.CatalogService;
import com.ebenyra.sportscatalog.domain.CatalogEntry;
import com.ebenyra.sportscatalog.domain.CatalogKind;
import com.ebenyra.sportscatalog.domain.CatalogRevision;
import com.ebenyra.sportscatalog.domain.CatalogSnapshot;
import com.ebenyra.sportscatalog.domain.CatalogState;
import com.ebenyra.sportscatalog.domain.Definition;
import java.time.DateTimeException;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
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

    /** What the API states about an entry. */
    public record EntryView(
            UUID id,
            UUID tenantId,
            CatalogKind kind,
            UUID parentId,
            String code,
            int latestRevision,
            int activeRevision,
            long version,
            boolean archived) {}

    public record RevisionView(int revision, CatalogState state, String name, Definition definition) {}

    public record SnapshotView(EntryView entry, RevisionView revision) {}

    public record PageView(List<EntryView> entries, UUID next) {
        public PageView {
            entries = List.copyOf(entries);
        }
    }

    private static EntryView view(CatalogEntry entry) {
        return new EntryView(
                entry.id(),
                entry.tenantId(),
                entry.kind(),
                entry.parentId(),
                entry.code(),
                entry.latestRevision(),
                entry.activeRevision(),
                entry.version(),
                entry.archived());
    }

    private static SnapshotView view(CatalogSnapshot snapshot) {
        CatalogRevision revision = snapshot.revision();
        return new SnapshotView(
                view(snapshot.entry()),
                new RevisionView(revision.revision(), revision.state(), revision.name(), revision.definition()));
    }

    @PostMapping
    public SnapshotView create(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @RequestBody CreateRequest request) {
        CatalogKind kind = kind(collection);
        return view(service.create(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind,
                request.parentId(),
                request.code(),
                request.name(),
                definition(kind, request.definition())));
    }

    @PostMapping("/{id}/revisions")
    public SnapshotView revise(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody ReviseRequest request) {
        CatalogKind kind = kind(collection);
        return view(service.revise(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind,
                id,
                expected(request.expectedRevision()),
                request.name(),
                definition(kind, request.definition())));
    }

    @PostMapping("/{id}/revisions/{revision}/activation")
    public SnapshotView activate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @PathVariable int revision,
            @RequestBody ActivateRequest request) {
        return view(service.activate(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind(collection),
                id,
                revision));
    }

    @PostMapping("/{id}/archive")
    public SnapshotView archive(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestBody ArchiveRequest request) {
        return view(service.archive(
                command(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason()),
                kind(collection),
                id,
                expected(request.expectedRevision())));
    }

    @GetMapping("/{id}")
    public SnapshotView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String revision) {
        caller.require(READ);
        return view(service.get(
                caller.scope(tenantId, bookId).tenantId(), kind(collection), id, stated(revision, Integer::valueOf)));
    }

    @GetMapping
    public PageView list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable String collection,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String parentId,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        caller.require(READ);
        CatalogService.Page page = service.list(
                caller.scope(tenantId, bookId).tenantId(),
                kind(collection),
                stated(parentId, UUID::fromString),
                stated(after, UUID::fromString),
                limit);
        return new PageView(page.entries().stream().map(CatalogController::view).toList(), page.next());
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

    /** A parameter that is present but blank or malformed is refused: it never widens what is returned. */
    private static <T> T stated(String value, Function<String, T> parse) {
        if (value == null) {
            return null;
        }
        try {
            return parse.apply(value);
        } catch (IllegalArgumentException | DateTimeException malformed) {
            throw Problem.invalid("INVALID_REQUEST", "A parameter is blank or malformed");
        }
    }
}
