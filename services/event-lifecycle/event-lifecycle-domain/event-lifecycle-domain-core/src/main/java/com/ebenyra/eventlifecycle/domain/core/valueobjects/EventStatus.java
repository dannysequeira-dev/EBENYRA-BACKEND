package com.ebenyra.eventlifecycle.domain.core.valueobjects;

/** The sporting status of a fixture. It says nothing about a market, a result or a payout. */
public enum EventStatus {
    DRAFT(null),
    SCHEDULED("EventScheduled"),
    POSTPONED("EventPostponed"),
    IN_PROGRESS("EventInProgress"),
    SUSPENDED("EventSuspended"),
    ENDED("EventEnded"),
    CANCELLED("EventCancelled"),
    ABANDONED("EventAbandoned");

    private final String fact;

    EventStatus(String fact) {
        this.fact = fact;
    }

    /** The fact that states arriving at this status. */
    public String fact() {
        return fact;
    }

    public boolean canMoveTo(EventStatus next) {
        return switch (this) {
            case DRAFT -> next == SCHEDULED || next == CANCELLED;
            case SCHEDULED -> next == IN_PROGRESS || next == POSTPONED || next == CANCELLED;
            case POSTPONED -> next == SCHEDULED || next == CANCELLED;
            case IN_PROGRESS -> next == SUSPENDED || next == ENDED || next == ABANDONED;
            case SUSPENDED -> next == IN_PROGRESS || next == ENDED || next == ABANDONED;
            case ENDED, CANCELLED, ABANDONED -> false;
        };
    }

    public boolean reschedulable() {
        return this == DRAFT || this == SCHEDULED || this == POSTPONED;
    }
}
