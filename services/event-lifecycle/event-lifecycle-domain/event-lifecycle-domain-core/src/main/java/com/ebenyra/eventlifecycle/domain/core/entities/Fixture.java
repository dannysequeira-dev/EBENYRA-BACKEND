package com.ebenyra.eventlifecycle.domain.core.entities;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.CatalogRef;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.EventStatus;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Participation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A canonical fixture at one revision. Every mutation answers the next revision; nothing is changed in place. */
public record Fixture(
        UUID id,
        UUID tenantId,
        String fixtureKey,
        CatalogRef sport,
        CatalogRef competition,
        CatalogRef season,
        List<Participation> participants,
        EventStatus status,
        Instant scheduledStart,
        int revision,
        Instant statusChangedAt) {

    public Fixture {
        participants = List.copyOf(participants);
    }

    /** The result of a mutation: the next revision and the facts that state what changed. */
    public record Next(Fixture fixture, List<String> facts) {
        public Next {
            facts = List.copyOf(facts);
        }
    }

    /**
     * Moves to another status. Leaving a postponement for SCHEDULED states the schedule again, and a changed one is
     * a reschedule of the same revision. No other transition takes a schedule.
     */
    public Next moveTo(EventStatus next, Instant start, Instant now) {
        if (!status.canMoveTo(next)) {
            throw Problem.conflict("INVALID_TRANSITION", "The status " + status + " does not lead to " + next);
        }
        boolean resumedSchedule = status == EventStatus.POSTPONED && next == EventStatus.SCHEDULED;
        if (resumedSchedule != (start != null)) {
            throw Problem.invalid(
                    "INVALID_SCHEDULE", "A schedule is stated when, and only when, a postponed fixture is scheduled");
        }
        Instant scheduled = start == null ? scheduledStart : start;
        List<String> facts = new ArrayList<>(List.of(next.fact()));
        if (!scheduled.equals(scheduledStart)) {
            facts.add("EventRescheduled");
        }
        return new Next(at(next, scheduled, now), facts);
    }

    public Next reschedule(Instant start) {
        if (!status.reschedulable()) {
            throw Problem.conflict("NOT_RESCHEDULABLE", "A fixture that is " + status + " keeps its schedule");
        }
        if (start.equals(scheduledStart)) {
            throw Problem.invalid("INVALID_SCHEDULE", "The fixture already has this schedule");
        }
        return new Next(at(status, start, statusChangedAt), List.of("EventRescheduled"));
    }

    /** A new or removed link is an accepted mutation of the fixture, without a change of its own values. */
    public Next familyChanged() {
        return new Next(at(status, scheduledStart, statusChangedAt), List.of("EventFamilyChanged"));
    }

    private Fixture at(EventStatus next, Instant start, Instant changedAt) {
        return new Fixture(
                id,
                tenantId,
                fixtureKey,
                sport,
                competition,
                season,
                participants,
                next,
                start,
                revision + 1,
                changedAt);
    }
}
