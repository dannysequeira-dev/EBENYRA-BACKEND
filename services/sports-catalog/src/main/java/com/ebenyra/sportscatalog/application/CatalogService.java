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
import com.ebenyra.sportscatalog.domain.CatalogSnapshot;
import com.ebenyra.sportscatalog.domain.CatalogState;
import com.ebenyra.sportscatalog.domain.Definition;
import com.ebenyra.sportscatalog.domain.Definitions;
import java.util.ArrayList;
import java.util.Arrays;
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
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
        }
    }

    public record Page(List<CatalogEntry> entries, UUID next) {
        public Page {
            entries = List.copyOf(entries);
        }
    }

    public CatalogSnapshot create(
            Command command, CatalogKind kind, UUID parentId, String code, String name, Definition definition) {
        CatalogRules.requireCode(code);
        CatalogRules.requireName(name);
        requireShape(kind, definition);
        CatalogRules.requireBounded(definition);
        if ((kind.parent() == null) != (parentId == null)) {
            throw Problem.invalid("INVALID_PARENT", "A sport has no parent and every other entry names one");
        }
        String hash = hash(command, definition, "create", kind, parentId, code, name);
        return apply(command, hash, () -> {
            if (parentId != null) {
                for (CatalogEntry ancestor : lockAncestors(command.tenantId(), kind, parentId)) {
                    if (ancestor.archived()) {
                        throw Problem.conflict("PARENT_ARCHIVED", "The parent or its sport is archived");
                    }
                }
            }
            CatalogEntry entry =
                    new CatalogEntry(UUID.randomUUID(), command.tenantId(), kind, parentId, code, 1, 0, 1, false);
            CatalogRevision first = new CatalogRevision(1, CatalogState.DRAFT, name, definition);
            store.create(entry, first, command.actor(), command.reason());
            if (kind == CatalogKind.SPORT) {
                record("SportRegistered", entry, 1, command);
            }
            return new CatalogSnapshot(entry, first);
        });
    }

    /** A new draft. The expected revision is the newest one that the caller saw. */
    public CatalogSnapshot revise(
            Command command, CatalogKind kind, UUID id, int expectedRevision, String name, Definition definition) {
        CatalogRules.requireName(name);
        requireShape(kind, definition);
        CatalogRules.requireBounded(definition);
        String hash = hash(command, definition, "revise", kind, id, expectedRevision, name);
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
            CatalogRevision draft = new CatalogRevision(next, CatalogState.DRAFT, name, definition);
            store.saveRevision(changed, draft, command.actor(), command.reason());
            return new CatalogSnapshot(changed, draft);
        });
    }

    /** Makes the newest draft usable, after checking that it is complete and that what it refers to is usable. */
    public CatalogSnapshot activate(Command command, CatalogKind kind, UUID id, int revision) {
        String hash = hash(command, null, "activate", kind, id, revision);
        return apply(command, hash, () -> {
            CatalogEntry entry = lockCurrent(command.tenantId(), kind, id, revision);
            CatalogRevision draft = store.revision(id, revision).orElseThrow(Problem::notFound);
            if (draft.state() == CatalogState.ACTIVE) {
                throw Problem.conflict("ALREADY_ACTIVE", "The revision is already active");
            }
            CatalogRules.requireComplete(draft.definition());
            requireSameParticipantType(entry, draft.definition());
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
            String fact = activationFact(kind);
            if (fact != null) {
                record(fact, changed, revision, command);
            }
            return new CatalogSnapshot(
                    changed, new CatalogRevision(revision, CatalogState.ACTIVE, draft.name(), draft.definition()));
        });
    }

    /** Stops new use. What already refers to the entry keeps resolving. */
    public CatalogSnapshot archive(Command command, CatalogKind kind, UUID id, int expectedRevision) {
        String hash = hash(command, null, "archive", kind, id, expectedRevision);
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
            // The fact states that the entry is archived: a consumer stops new use of it.
            String fact = activationFact(kind);
            if (fact != null) {
                record(fact, changed, expectedRevision, command);
            }
            return new CatalogSnapshot(
                    changed, store.revision(id, expectedRevision).orElseThrow(Problem::notFound));
        });
    }

    private static String activationFact(CatalogKind kind) {
        return switch (kind) {
            case SPORT -> "CatalogSchemaUpdated";
            case COMPETITION -> "CompetitionPublished";
            case PARTICIPANT -> "ParticipantChanged";
            case SEASON -> null;
        };
    }

    /** The named revision, or else the newest active one, or else the newest draft. */
    public CatalogSnapshot get(UUID tenantId, CatalogKind kind, UUID id, Integer revision) {
        return transaction.snapshot(() -> {
            CatalogEntry entry = require(tenantId, id, kind);
            int wanted = revision != null
                    ? revision
                    : entry.activeRevision() > 0 ? entry.activeRevision() : entry.latestRevision();
            return new CatalogSnapshot(entry, store.revision(id, wanted).orElseThrow(Problem::notFound));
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

    /** The change, its facts, its receipt and the answer that a repeat gets are one transaction. */
    private CatalogSnapshot apply(Command command, String hash, Supplier<CatalogSnapshot> change) {
        return transaction.call(() -> {
            var earlier = receipts.claim(command.tenantId(), command.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return earlier.get();
            }
            CatalogSnapshot applied = change.get();
            receipts.complete(command.tenantId(), command.idempotencyKey(), applied);
            return applied;
        });
    }

    private void record(String type, CatalogEntry entry, int revision, Command command) {
        facts.record(type, entry, revision, command.actor(), command.idempotencyKey());
    }

    /**
     * The parent and, above a season, the sport, locked against being archived until this transaction ends. Locks
     * on several entries are always taken from the parent upwards.
     */
    private List<CatalogEntry> lockAncestors(UUID tenantId, CatalogKind kind, UUID parentId) {
        CatalogEntry parent = store.lockShared(tenantId, parentId)
                .filter(found -> found.kind() == kind.parent())
                .orElseThrow(Problem::notFound);
        if (parent.parentId() == null) {
            return List.of(parent);
        }
        return List.of(parent, store.lockShared(tenantId, parent.parentId()).orElseThrow(Problem::notFound));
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
            List<CatalogEntry> ancestors = lockAncestors(entry.tenantId(), entry.kind(), entry.parentId());
            if (!ancestors.stream().allMatch(CatalogEntry::usable)) {
                throw unusable("The parent or its sport is not active");
            }
            sportId = ancestors.getLast().id();
        }
        if (definition instanceof Definition.Season season) {
            requireParticipants(entry.tenantId(), sportId, season.participantIds(), null);
        }
        if (definition instanceof Definition.Participant participant) {
            requireParticipants(
                    entry.tenantId(), sportId, participant.rosterIds(), Definition.ParticipantType.INDIVIDUAL);
        }
    }

    private void requireParticipants(UUID tenantId, UUID sportId, List<UUID> members, Definition.ParticipantType type) {
        // Locked in identity order, so that two activations cannot wait for each other.
        for (UUID id : members.stream().sorted().toList()) {
            CatalogEntry member = store.lockShared(tenantId, id)
                    .filter(found -> found.kind() == CatalogKind.PARTICIPANT
                            && found.parentId().equals(sportId)
                            && found.usable())
                    .orElseThrow(() -> unusable("A listed participant is not an active participant of the sport"));
            if (type != null && activeType(member) != type) {
                throw unusable("A roster lists individuals");
            }
        }
    }

    private Definition.ParticipantType activeType(CatalogEntry participant) {
        Definition active = store.revision(participant.id(), participant.activeRevision())
                .orElseThrow(Problem::notFound)
                .definition();
        return active instanceof Definition.Participant listed ? listed.type() : null;
    }

    /** What lists a participant relies on its type, so an active participant never changes it. */
    private void requireSameParticipantType(CatalogEntry entry, Definition definition) {
        if (entry.activeRevision() > 0
                && definition instanceof Definition.Participant next
                && activeType(entry) != next.type()) {
            throw Problem.conflict("PARTICIPANT_TYPE_FIXED", "An active participant keeps its type");
        }
    }

    private static Problem unusable(String message) {
        return Problem.conflict("UNUSABLE_REFERENCE", message);
    }

    /**
     * Every value is hashed as a field of its own, with the length of each list before it, so that two different
     * commands never render the same.
     */
    private static String hash(Command command, Definition definition, Object... fields) {
        List<Object> all = new ArrayList<>(Arrays.asList(fields));
        all.add(command.reason());
        if (definition != null) {
            all.addAll(Definitions.fields(definition));
        }
        return RequestHash.of(all.toArray());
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
