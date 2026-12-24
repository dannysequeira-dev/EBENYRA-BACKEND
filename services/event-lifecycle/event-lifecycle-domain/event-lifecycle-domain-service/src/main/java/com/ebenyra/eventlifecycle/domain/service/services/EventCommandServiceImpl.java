package com.ebenyra.eventlifecycle.domain.service.services;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.policies.FixtureRules;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.CatalogRef;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Change;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Participation;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.RelationType;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Relationship;
import com.ebenyra.eventlifecycle.domain.service.dto.command.ChangeStatus;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CommandContext;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CreateEvent;
import com.ebenyra.eventlifecycle.domain.service.dto.command.RelateEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.command.Reschedule;
import com.ebenyra.eventlifecycle.domain.service.dto.message.LifecycleFact;
import com.ebenyra.eventlifecycle.domain.service.dto.response.CommandReply;
import com.ebenyra.eventlifecycle.domain.service.mappers.EventViews;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.EventReceipts;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.FixtureRepository;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventCommandService;
import com.ebenyra.eventlifecycle.domain.service.ports.output.CatalogReferences;
import com.ebenyra.eventlifecycle.domain.service.ports.output.message.LifecycleFacts;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

public final class EventCommandServiceImpl implements EventCommandService {

    private final FixtureRepository fixtures;
    private final EventReceipts receipts;
    private final LifecycleFacts facts;
    private final CatalogReferences catalog;
    private final UnitOfWork transaction;
    private final Clock clock;

    public EventCommandServiceImpl(
            FixtureRepository fixtures,
            EventReceipts receipts,
            LifecycleFacts facts,
            CatalogReferences catalog,
            UnitOfWork transaction,
            Clock clock) {
        this.fixtures = fixtures;
        this.receipts = receipts;
        this.facts = facts;
        this.catalog = catalog;
        this.transaction = transaction;
        this.clock = clock;
    }

    @Override
    public CommandReply create(CommandContext context, CreateEvent command) {
        FixtureRules.requireKey(command.fixtureKey());
        Instant start = schedule(command.scheduledStart());
        CatalogRef sport = reference(command.sport());
        CatalogRef competition = reference(command.competition());
        CatalogRef season = reference(command.season());
        List<Participation> participants = participations(command.participants());
        FixtureRules.requireParticipants(participants);

        List<Object> fields = new ArrayList<>(List.of(
                "create",
                command.fixtureKey(),
                context.reason(),
                start,
                sport,
                competition,
                season,
                participants.size()));
        participants.forEach(participation -> {
            fields.add(participation.participant());
            fields.add(participation.role());
            fields.add(participation.roster().size());
            fields.addAll(participation.roster());
        });
        String hash = RequestHash.of(fields.toArray());
        // A repeat is answered before the catalog is asked: what was accepted once stays accepted.
        var earlier = transaction.snapshot(() -> receipts.find(context.tenantId(), context.idempotencyKey(), hash));
        if (earlier.isPresent()) {
            return EventViews.reply(earlier.get());
        }
        // Outside any transaction. The references can still be archived before the commit; they stay readable.
        new CatalogCheck(catalog, context, clock).require(sport, competition, season, participants);

        return apply(context, hash, () -> {
            Instant now = now();
            Fixture fixture = new Fixture(
                    UUID.randomUUID(),
                    context.tenantId(),
                    command.fixtureKey(),
                    sport,
                    competition,
                    season,
                    participants,
                    EventStatus.DRAFT,
                    start,
                    1,
                    now);
            Change change = new Change(List.of("EventCreated"), null, null, context.actor(), context.reason(), now);
            fixtures.create(fixture, change);
            record(context, fixture, change, null);
            return new EventReceipts.Outcome(List.of(fixture), null);
        });
    }

    @Override
    public CommandReply changeStatus(CommandContext context, ChangeStatus command) {
        EventStatus next = status(command.status());
        Instant start = command.scheduledStart() == null ? null : schedule(command.scheduledStart());
        int expected = expected(command.expectedRevision());
        String hash = RequestHash.of("status", command.eventId(), expected, next, start, context.reason());
        return apply(context, hash, () -> {
            Fixture current = lockCurrent(context.tenantId(), command.eventId(), expected);
            Instant now = now();
            return store(context, current, current.moveTo(next, start, now), now);
        });
    }

    @Override
    public CommandReply reschedule(CommandContext context, Reschedule command) {
        Instant start = schedule(command.scheduledStart());
        int expected = expected(command.expectedRevision());
        String hash = RequestHash.of("schedule", command.eventId(), expected, start, context.reason());
        return apply(context, hash, () -> {
            Fixture current = lockCurrent(context.tenantId(), command.eventId(), expected);
            return store(context, current, current.reschedule(start), now());
        });
    }

    @Override
    public CommandReply relate(CommandContext context, RelateEvents command) {
        RelationType type = relationType(command.type());
        if (command.sourceId() == null || command.targetId() == null) {
            throw Problem.invalid("INVALID_RELATIONSHIP", "A link names a source and a target");
        }
        int sourceRevision = expected(command.expectedSourceRevision());
        int targetRevision = expected(command.expectedTargetRevision());
        Relationship link = Relationship.of(UUID.randomUUID(), type, command.sourceId(), command.targetId());
        String hash = RequestHash.of(
                "relate",
                type,
                command.sourceId(),
                sourceRevision,
                command.targetId(),
                targetRevision,
                context.reason());
        return apply(context, hash, () -> {
            UUID tenant = context.tenantId();
            // One link at a time per tenant: the cycle check sees every link that was committed before.
            fixtures.lockRelationships(tenant);
            boolean sourceFirst = command.sourceId().compareTo(command.targetId()) < 0;
            Fixture first = lockCurrent(
                    tenant,
                    sourceFirst ? command.sourceId() : command.targetId(),
                    sourceFirst ? sourceRevision : targetRevision);
            Fixture second = lockCurrent(
                    tenant,
                    sourceFirst ? command.targetId() : command.sourceId(),
                    sourceFirst ? targetRevision : sourceRevision);
            if (fixtures.linked(tenant, link.type(), link.sourceId(), link.targetId())) {
                throw Problem.conflict("DUPLICATE_RELATIONSHIP", "The link already exists");
            }
            if (type == RelationType.PARENT_CHILD && fixtures.isAncestor(tenant, link.targetId(), link.sourceId())) {
                throw Problem.conflict("RELATIONSHIP_CYCLE", "The link would close a cycle");
            }
            Instant now = now();
            fixtures.link(tenant, link, context.actor(), context.reason(), now);
            Fixture source = sourceFirst ? first : second;
            Fixture target = sourceFirst ? second : first;
            return new EventReceipts.Outcome(
                    List.of(changeFamily(context, source, link, now), changeFamily(context, target, link, now)), link);
        });
    }

    private Fixture changeFamily(CommandContext context, Fixture current, Relationship link, Instant now) {
        Fixture.Next next = current.familyChanged();
        Change change = change(context, current, next, now);
        fixtures.save(next.fixture(), change);
        record(context, next.fixture(), change, link);
        return next.fixture();
    }

    private EventReceipts.Outcome store(CommandContext context, Fixture current, Fixture.Next next, Instant now) {
        Change change = change(context, current, next, now);
        fixtures.save(next.fixture(), change);
        record(context, next.fixture(), change, null);
        return new EventReceipts.Outcome(List.of(next.fixture()), null);
    }

    private Change change(CommandContext context, Fixture current, Fixture.Next next, Instant now) {
        return new Change(
                next.facts(), current.status(), current.scheduledStart(), context.actor(), context.reason(), now);
    }

    private void record(CommandContext context, Fixture fixture, Change change, Relationship link) {
        boolean moved = change.previousScheduledStart() != null
                && !change.previousScheduledStart().equals(fixture.scheduledStart());
        for (String type : change.facts()) {
            facts.record(new LifecycleFact(
                    type,
                    fixture.tenantId(),
                    fixture.id(),
                    fixture.revision(),
                    fixture.sport().id(),
                    fixture.competition().id(),
                    fixture.season().id(),
                    change.previousStatus() == null
                            ? null
                            : change.previousStatus().name(),
                    fixture.status().name(),
                    moved ? change.previousScheduledStart() : null,
                    fixture.scheduledStart(),
                    fixture.statusChangedAt(),
                    link == null ? null : link.id(),
                    link == null ? null : link.type().name(),
                    link == null ? null : link.sourceId(),
                    link == null ? null : link.targetId(),
                    context.actor(),
                    context.idempotencyKey(),
                    change.at()));
        }
    }

    /** The change, its history, its facts and its receipt are one transaction. */
    private CommandReply apply(CommandContext context, String hash, Supplier<EventReceipts.Outcome> work) {
        return EventViews.reply(transaction.call(() -> {
            var earlier = receipts.claim(context.tenantId(), context.idempotencyKey(), hash);
            if (earlier.isPresent()) {
                return earlier.get();
            }
            EventReceipts.Outcome applied = work.get();
            receipts.complete(context.tenantId(), context.idempotencyKey(), applied);
            return applied;
        }));
    }

    private Fixture lockCurrent(UUID tenantId, UUID id, int expectedRevision) {
        Fixture current = fixtures.lock(tenantId, id).orElseThrow(Problem::notFound);
        if (current.revision() != expectedRevision) {
            throw Problem.conflict("STALE_REVISION", "The event has another current revision");
        }
        return current;
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant schedule(Instant start) {
        if (start == null
                || start.isBefore(Instant.parse("1900-01-01T00:00:00Z"))
                || start.isAfter(Instant.parse("2200-01-01T00:00:00Z"))) {
            throw Problem.invalid("INVALID_SCHEDULE", "A scheduled start in UTC is required");
        }
        return start.truncatedTo(ChronoUnit.MICROS);
    }

    private static int expected(Integer revision) {
        if (revision == null) {
            throw Problem.invalid("INVALID_REQUEST", "The expected revision is required");
        }
        return revision;
    }

    private static CatalogRef reference(CreateEvent.Reference reference) {
        if (reference == null || reference.id() == null || reference.revision() == null || reference.revision() < 1) {
            throw Problem.invalid("INVALID_FIXTURE", "Every catalog reference names an identity and a revision");
        }
        return new CatalogRef(reference.id(), reference.revision());
    }

    private static List<Participation> participations(List<CreateEvent.Participant> participants) {
        if (participants == null || participants.size() > FixtureRules.MAX_PARTICIPANTS) {
            throw Problem.invalid("INVALID_FIXTURE", "A bounded list of participants is required");
        }
        return participants.stream()
                .map(participant -> {
                    if (participant == null
                            || (participant.roster() != null
                                    && participant.roster().size() > FixtureRules.MAX_REFERENCES)) {
                        throw Problem.invalid("INVALID_FIXTURE", "A participant and a bounded roster are required");
                    }
                    return new Participation(
                            reference(new CreateEvent.Reference(participant.id(), participant.revision())),
                            participant.role(),
                            participant.roster() == null
                                    ? List.of()
                                    : participant.roster().stream()
                                            .map(EventCommandServiceImpl::reference)
                                            .toList());
                })
                .toList();
    }

    private static EventStatus status(String value) {
        for (EventStatus status : EventStatus.values()) {
            if (status.name().equals(value)) {
                return status;
            }
        }
        throw Problem.invalid("INVALID_REQUEST", "An unknown status is stated");
    }

    private static RelationType relationType(String value) {
        for (RelationType type : RelationType.values()) {
            if (type.name().equals(value)) {
                return type;
            }
        }
        throw Problem.invalid("INVALID_RELATIONSHIP", "An unknown link type is stated");
    }
}
