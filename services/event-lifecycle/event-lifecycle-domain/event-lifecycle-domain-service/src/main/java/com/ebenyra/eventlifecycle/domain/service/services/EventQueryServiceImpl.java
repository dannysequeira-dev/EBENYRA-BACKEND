package com.ebenyra.eventlifecycle.domain.service.services;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.core.entities.Fixture;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.service.dto.query.ListEvents;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventHistory;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventPage;
import com.ebenyra.eventlifecycle.domain.service.dto.response.EventView;
import com.ebenyra.eventlifecycle.domain.service.mappers.EventViews;
import com.ebenyra.eventlifecycle.domain.service.ports.dataaccess.FixtureRepository;
import com.ebenyra.eventlifecycle.domain.service.ports.input.service.EventQueryService;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class EventQueryServiceImpl implements EventQueryService {

    private final FixtureRepository fixtures;
    private final UnitOfWork transaction;

    public EventQueryServiceImpl(FixtureRepository fixtures, UnitOfWork transaction) {
        this.fixtures = fixtures;
        this.transaction = transaction;
    }

    @Override
    public EventView get(UUID tenantId, UUID eventId, Integer revision) {
        return EventViews.view(transaction.snapshot(() -> (revision == null
                        ? fixtures.find(tenantId, eventId)
                        : fixtures.findRevision(tenantId, eventId, revision))
                .orElseThrow(Problem::notFound)));
    }

    @Override
    public EventHistory history(UUID tenantId, UUID eventId) {
        List<FixtureRepository.Revision> revisions = transaction.snapshot(() -> fixtures.history(tenantId, eventId));
        if (revisions.isEmpty()) {
            throw Problem.notFound();
        }
        return new EventHistory(
                eventId,
                revisions.stream()
                        .map(revision -> new EventHistory.Entry(
                                revision.fixture().revision(),
                                revision.change().facts(),
                                revision.change().previousStatus() == null
                                        ? null
                                        : revision.change().previousStatus().name(),
                                revision.fixture().status().name(),
                                revision.change().previousScheduledStart(),
                                revision.fixture().scheduledStart(),
                                revision.change().actor(),
                                revision.change().reason(),
                                revision.change().at()))
                        .toList());
    }

    @Override
    public EventPage list(UUID tenantId, ListEvents query) {
        if (query.limit() < 1 || query.limit() > 100) {
            throw invalid("The limit must be between 1 and 100");
        }
        if (query.startFrom() != null
                && query.startTo() != null
                && !query.startFrom().isBefore(query.startTo())) {
            throw invalid("The start range is empty");
        }
        Position after = Position.read(query.cursor());
        FixtureRepository.Criteria criteria = new FixtureRepository.Criteria(
                statusOf(query.view(), query.status()),
                query.sportId(),
                query.competitionId(),
                query.seasonId(),
                query.startFrom(),
                query.startTo(),
                after == null ? null : after.start(),
                after == null ? null : after.id(),
                query.limit() + 1);
        List<Fixture> found = transaction.snapshot(() -> fixtures.search(tenantId, criteria));
        boolean more = found.size() > query.limit();
        List<Fixture> page = more ? found.subList(0, query.limit()) : found;
        return new EventPage(
                page.stream().map(EventViews::view).toList(),
                more
                        ? new Position(
                                        page.getLast().scheduledStart(),
                                        page.getLast().id())
                                .write()
                        : null);
    }

    /** LIVE is the explicit status, never a comparison of the schedule with the clock. */
    private static EventStatus statusOf(String view, String status) {
        if (view != null && status != null) {
            throw invalid("State a view or a status, not both");
        }
        if (status != null) {
            for (EventStatus known : EventStatus.values()) {
                if (known.name().equals(status)) {
                    return known;
                }
            }
            throw invalid("An unknown status is stated");
        }
        return switch (view == null ? "ALL" : view) {
            case "ALL" -> null;
            case "LIVE" -> EventStatus.IN_PROGRESS;
            case "UPCOMING" -> EventStatus.SCHEDULED;
            default -> throw invalid("An unknown view is stated");
        };
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_REQUEST", message);
    }

    /** Where the next page starts: after this schedule and identity. Every character is safe in a query string. */
    private record Position(Instant start, UUID id) {

        String write() {
            return start.getEpochSecond() + "." + start.getNano() + "_" + id;
        }

        static Position read(String cursor) {
            if (cursor == null) {
                return null;
            }
            try {
                String[] parts = cursor.split("[._]", 3);
                Instant start = Instant.ofEpochSecond(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
                return new Position(start, UUID.fromString(parts[2]));
            } catch (IllegalArgumentException | DateTimeException | ArrayIndexOutOfBoundsException malformed) {
                throw invalid("The cursor is malformed");
            }
        }
    }
}
