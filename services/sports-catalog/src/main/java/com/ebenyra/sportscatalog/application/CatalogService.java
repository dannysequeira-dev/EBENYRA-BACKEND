package com.ebenyra.sportscatalog.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.sportscatalog.application.port.CatalogFacts;
import com.ebenyra.sportscatalog.application.port.CatalogReceipts;
import com.ebenyra.sportscatalog.application.port.CatalogStore;
import com.ebenyra.sportscatalog.domain.CatalogEntry;
import com.ebenyra.sportscatalog.domain.CatalogKind;
import com.ebenyra.sportscatalog.domain.CatalogRevision;
import com.ebenyra.sportscatalog.domain.CatalogRules;
import com.ebenyra.sportscatalog.domain.CatalogState;
import com.ebenyra.sportscatalog.domain.Definition;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Manual maintenance of the canonical catalog. Every change is one local transaction. */
public class CatalogService {

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,160}");

    private final CatalogStore store;
    private final CatalogReceipts receipts;
    private final CatalogFacts facts;
    private final UnitOfWork transaction;

    public CatalogService(CatalogStore store, CatalogReceipts receipts, CatalogFacts facts, UnitOfWork transaction) {
        this.store = store;
        this.receipts = receipts;
        this.facts = facts;
        this.transaction = transaction;
    }

    /** Who asks for a change, why, and the key that makes a repeat harmless. */
    public record Command(UUID tenantId, String actor, String idempotencyKey, String reason) {
        public Command {
            if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
                throw Problem.invalid("INVALID_COMMAND_KEY", "A well-formed idempotency key is required");
            }
            if (reason == null || reason.isBlank() || reason.length() > 500) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
        }
    }

    /** An entry together with one of its revisions. */
    public record Snapshot(CatalogEntry entry, CatalogRevision revision) {}

    public record Page(List<CatalogEntry> entries, UUID next) {
        public Page {
            entries = List.copyOf(entries);
        }
    }

    public Snapshot create(
            Command command, CatalogKind kind, UUID parentId, String code, String name, Definition definition) {
        CatalogRules.requireCode(code);
        CatalogRules.requireName(name);
        requireShape(kind, definition);
        if ((kind.parent() == null) != (parentId == null)) {
            throw Problem.invalid("INVALID_PARENT", "A sport has no parent and every other entry names one");
        }
        String hash = RequestHash.of("create", kind, parentId, code, name, definition);
        return apply(command, hash, () -> {
            if (parentId != null) {
                CatalogEntry parent = require(command.tenantId(), parentId, kind.parent());
                if (parent.archived()) {
                    throw Problem.conflict("PARENT_ARCHIVED", "The parent is archived");
                }
            }
            CatalogEntry entry =
                    new CatalogEntry(UUID.randomUUID(), command.tenantId(), kind, parentId, code, 1, 0, 1, false);
            store.create(
                    entry,
                    new CatalogRevision(1, CatalogState.DRAFT, name, definition),
                    command.actor(),
                    command.reason());
            if (kind == CatalogKind.SPORT) {
                facts.record("SportRegistered", entry, 1, command.actor());
            }
            return new CatalogReceipts.Result(entry.id(), 1);
        });
    }

    /** A new draft. The expected revision is the newest one that the caller saw. */
    public Snapshot revise(
            Command command, CatalogKind kind, UUID id, int expectedRevision, String name, Definition definition) {
        CatalogRules.requireName(name);
        requireShape(kind, definition);
        String hash = RequestHash.of("revise", kind, id, expectedRevision, name, definition);
        return apply(command, hash, () -> {
            CatalogEntry entry = lockCurrent(command.tenantId(), kind, id, expectedRevision);
            int next = entry.latestRevision() + 1;
            CatalogEntry changed = new CatalogEntry(
                    id,
                    entry.tenantId(),
                    kind,
                    entry.parentId(),
                    entry.code(),
                    next,
                    entry.activeRevision(),
                    entry.version() + 1,
                    false);
            store.saveRevision(
                    changed,
                    new CatalogRevision(next, CatalogState.DRAFT, name, definition),
                    command.actor(),
                    command.reason());
            return new CatalogReceipts.Result(id, next);
        });
    }

    /** Makes the newest draft usable, after checking that it is complete and that what it refers to is usable. */
    public Snapshot activate(Command command, CatalogKind kind, UUID id, int revision) {
        String hash = RequestHash.of("activate", kind, id, revision);
        return apply(command, hash, () -> {
            CatalogEntry entry = lockCurrent(command.tenantId(), kind, id, revision);
            CatalogRevision draft = store.revision(id, revision).orElseThrow(Problem::notFound);
            if (draft.state() == CatalogState.ACTIVE) {
                throw Problem.conflict("ALREADY_ACTIVE", "The revision is already active");
            }
            CatalogRules.requireComplete(draft.definition());
            requireUsableReferences(entry, draft.definition());
            CatalogEntry changed = new CatalogEntry(
                    id,
                    entry.tenantId(),
                    kind,
                    entry.parentId(),
                    entry.code(),
                    revision,
                    revision,
                    entry.version() + 1,
                    false);
            store.activate(changed, revision, command.actor(), command.reason());
            String fact = switch (kind) {
                case SPORT -> "CatalogSchemaUpdated";
                case COMPETITION -> "CompetitionPublished";
                case PARTICIPANT -> "ParticipantChanged";
                case SEASON -> null;
            };
            if (fact != null) {
                facts.record(fact, changed, revision, command.actor());
            }
            return new CatalogReceipts.Result(id, revision);
        });
    }

    /** Stops new use. What already refers to the entry keeps resolving. */
    public Snapshot archive(Command command, CatalogKind kind, UUID id, int expectedRevision) {
        String hash = RequestHash.of("archive", kind, id, expectedRevision);
        return apply(command, hash, () -> {
            CatalogEntry entry = lockCurrent(command.tenantId(), kind, id, expectedRevision);
            CatalogEntry changed = new CatalogEntry(
                    id,
                    entry.tenantId(),
                    kind,
                    entry.parentId(),
                    entry.code(),
                    entry.latestRevision(),
                    entry.activeRevision(),
                    entry.version() + 1,
                    true);
            store.archive(changed, command.actor(), command.reason());
            if (kind == CatalogKind.PARTICIPANT) {
                facts.record("ParticipantChanged", changed, expectedRevision, command.actor());
            }
            return new CatalogReceipts.Result(id, expectedRevision);
        });
    }

    /** The named revision, or else the newest active one, or else the newest draft. */
    public Snapshot get(UUID tenantId, CatalogKind kind, UUID id, Integer revision) {
        return transaction.snapshot(() -> {
            CatalogEntry entry = require(tenantId, id, kind);
            int wanted = revision != null
                    ? revision
                    : entry.activeRevision() > 0 ? entry.activeRevision() : entry.latestRevision();
            return new Snapshot(entry, store.revision(id, wanted).orElseThrow(Problem::notFound));
        });
    }

    public Page list(UUID tenantId, CatalogKind kind, UUID parentId, UUID after, int limit) {
        if (limit < 1 || limit > 100) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 100");
        }
        return transaction.snapshot(() -> {
            List<CatalogEntry> found = store.list(tenantId, kind, parentId, after, limit + 1);
            boolean more = found.size() > limit;
            List<CatalogEntry> page = more ? found.subList(0, limit) : found;
            return new Page(page, more ? page.getLast().id() : null);
        });
    }

    private Snapshot apply(Command command, String hash, Supplier<CatalogReceipts.Result> change) {
        CatalogReceipts.Result result = transaction.call(() -> {
            var earlier = receipts.claim(command.tenantId(), command.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return earlier.get();
            }
            CatalogReceipts.Result applied = change.get();
            receipts.complete(command.tenantId(), command.idempotencyKey(), applied);
            return applied;
        });
        return transaction.snapshot(() -> new Snapshot(
                store.find(command.tenantId(), result.entryId()).orElseThrow(Problem::notFound),
                store.revision(result.entryId(), result.revision()).orElseThrow(Problem::notFound)));
    }

    private CatalogEntry require(UUID tenantId, UUID id, CatalogKind kind) {
        return store.find(tenantId, id).filter(entry -> entry.kind() == kind).orElseThrow(Problem::notFound);
    }

    private CatalogEntry lockCurrent(UUID tenantId, CatalogKind kind, UUID id, int expectedRevision) {
        CatalogEntry entry =
                store.lock(tenantId, id).filter(found -> found.kind() == kind).orElseThrow(Problem::notFound);
        if (entry.archived()) {
            throw Problem.conflict("ARCHIVED", "The entry is archived");
        }
        if (entry.latestRevision() != expectedRevision) {
            throw Problem.conflict("STALE_REVISION", "The entry has another newest revision");
        }
        return entry;
    }

    private void requireUsableReferences(CatalogEntry entry, Definition definition) {
        UUID sportId = null;
        if (entry.parentId() != null) {
            CatalogEntry parent = store.find(entry.tenantId(), entry.parentId()).orElseThrow(Problem::notFound);
            if (!parent.usable()) {
                throw unusable("The parent is not active");
            }
            sportId = entry.kind() == CatalogKind.SEASON ? parent.parentId() : parent.id();
        }
        if (definition instanceof Definition.Season season) {
            for (UUID member : season.participantIds()) {
                requireParticipant(entry.tenantId(), sportId, member, null);
            }
        }
        if (definition instanceof Definition.Participant participant) {
            for (UUID member : participant.rosterIds()) {
                requireParticipant(entry.tenantId(), sportId, member, Definition.ParticipantType.INDIVIDUAL);
            }
        }
    }

    private void requireParticipant(UUID tenantId, UUID sportId, UUID id, Definition.ParticipantType type) {
        CatalogEntry member = store.find(tenantId, id)
                .filter(found -> found.kind() == CatalogKind.PARTICIPANT
                        && found.parentId().equals(sportId)
                        && found.usable())
                .orElseThrow(() -> unusable("A listed participant is not an active participant of the sport"));
        if (type != null
                && !(store.revision(id, member.activeRevision())
                                        .orElseThrow(Problem::notFound)
                                        .definition()
                                instanceof Definition.Participant listed
                        && listed.type() == type)) {
            throw unusable("A roster lists individuals");
        }
    }

    private static Problem unusable(String message) {
        return Problem.conflict("UNUSABLE_REFERENCE", message);
    }

    private static void requireShape(CatalogKind kind, Definition definition) {
        boolean matches = switch (kind) {
            case SPORT -> definition instanceof Definition.Sport;
            case COMPETITION -> definition instanceof Definition.Competition;
            case SEASON -> definition instanceof Definition.Season;
            case PARTICIPANT -> definition instanceof Definition.Participant;
        };
        if (!matches) {
            throw Problem.invalid("INVALID_DEFINITION", "The definition does not fit the kind of the entry");
        }
    }
}
