package com.ebenyra.eventlifecycle.application.rest.controllers;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.service.dto.command.ChangeStatus;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CommandContext;
import com.ebenyra.eventlifecycle.domain.service.dto.command.CreateEvent;
import com.ebenyra.eventlifecycle.domain.service.dto.command.RelateEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.command.Reschedule;
import com.ebenyra.eventlifecycle.domain.service.dto.query.ListEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.response.CommandReply;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventHistory;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventPage;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventView;
import com.ebenyra.eventlifecycle.domain.service.policies.EventPermissions;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventCommandService;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventQueryService;
import com.ebenyra.infrastructure.platform.Caller;
import java.time.DateTimeException;
import java.time.Instant;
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

/** Internal operator API of fixtures. The tenant and book of a request are claims that the credential must cover. */
@RestController
@RequestMapping("/internal/v1")
public class EventController {

    private final EventCommandService commands;
    private final EventQueryService queries;

    public EventController(EventCommandService commands, EventQueryService queries) {
        this.commands = commands;
        this.queries = queries;
    }

    public record CreateRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            String fixtureKey,
            CreateEvent.Reference sport,
            CreateEvent.Reference competition,
            CreateEvent.Reference season,
            List<CreateEvent.Participant> participants,
            Instant scheduledStart) {
        public CreateRequest {
            // A missing list stays missing, so that the use case can refuse it.
            participants = participants == null
                    ? null
                    : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(participants));
        }
    }

    public record StatusRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            Integer expectedRevision,
            String status,
            Instant scheduledStart) {}

    public record ScheduleRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            Integer expectedRevision,
            Instant scheduledStart) {}

    public record RelationshipRequest(
            UUID tenantId,
            UUID bookId,
            String idempotencyKey,
            String reason,
            String type,
            UUID sourceId,
            Integer expectedSourceRevision,
            UUID targetId,
            Integer expectedTargetRevision) {}

    @PostMapping("/events")
    public EventView create(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody CreateRequest request) {
        CommandContext context =
                context(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        return commands.create(
                        context,
                        new CreateEvent(
                                request.fixtureKey(),
                                request.sport(),
                                request.competition(),
                                request.season(),
                                request.participants(),
                                request.scheduledStart()))
                .events()
                .getFirst();
    }

    @PostMapping("/events/{id}/status")
    public EventView changeStatus(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody StatusRequest request) {
        CommandContext context =
                context(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        return commands.changeStatus(
                        context,
                        new ChangeStatus(id, request.expectedRevision(), request.status(), request.scheduledStart()))
                .events()
                .getFirst();
    }

    @PostMapping("/events/{id}/schedule")
    public EventView reschedule(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody ScheduleRequest request) {
        CommandContext context =
                context(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        return commands.reschedule(context, new Reschedule(id, request.expectedRevision(), request.scheduledStart()))
                .events()
                .getFirst();
    }

    @PostMapping("/event-relationships")
    public CommandReply relate(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody RelationshipRequest request) {
        CommandContext context =
                context(caller, request.tenantId(), request.bookId(), request.idempotencyKey(), request.reason());
        return commands.relate(
                context,
                new RelateEvents(
                        request.type(),
                        request.sourceId(),
                        request.expectedSourceRevision(),
                        request.targetId(),
                        request.expectedTargetRevision()));
    }

    @GetMapping("/events/{id}")
    public EventView get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String revision) {
        return queries.get(readable(caller, tenantId, bookId), id, stated(revision, Integer::valueOf));
    }

    @GetMapping("/events/{id}/history")
    public EventHistory history(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "0") int after,
            @RequestParam(defaultValue = "50") int limit) {
        return queries.history(readable(caller, tenantId, bookId), id, after, limit);
    }

    @GetMapping("/events")
    public EventPage list(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(required = false) String view,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sportId,
            @RequestParam(required = false) String competitionId,
            @RequestParam(required = false) String seasonId,
            @RequestParam(required = false) String startFrom,
            @RequestParam(required = false) String startTo,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "50") int limit) {
        return queries.list(
                readable(caller, tenantId, bookId),
                new ListEvents(
                        view,
                        status,
                        stated(sportId, UUID::fromString),
                        stated(competitionId, UUID::fromString),
                        stated(seasonId, UUID::fromString),
                        stated(startFrom, Instant::parse),
                        stated(startTo, Instant::parse),
                        cursor,
                        limit));
    }

    private static UUID readable(Caller caller, UUID tenantId, UUID bookId) {
        caller.require(EventPermissions.READ);
        return caller.scope(tenantId, bookId).tenantId();
    }

    private static CommandContext context(Caller caller, UUID tenantId, UUID bookId, String key, String reason) {
        caller.require(EventPermissions.WRITE);
        var scope = caller.scope(tenantId, bookId);
        return new CommandContext(scope.tenantId(), scope.bookId(), caller.name(), key, reason);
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
