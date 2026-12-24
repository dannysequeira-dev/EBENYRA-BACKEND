package com.ebenyra.sportscatalog.domain;

import java.util.List;
import java.util.UUID;

/** The semantic content of one revision. Its shape depends on the kind of the entry. */
public sealed interface Definition {

    /** The scoring, periods, game-event types and statistics of a sport: one revision pins the whole schema. */
    record Sport(Scoring scoring, List<Period> periods, List<Measure> eventTypes, List<Measure> statistics)
            implements Definition {
        public Sport {
            periods = periods == null ? List.of() : List.copyOf(periods);
            eventTypes = eventTypes == null ? List.of() : List.copyOf(eventTypes);
            statistics = statistics == null ? List.of() : List.copyOf(statistics);
        }
    }

    record Competition() implements Definition {}

    record Season(List<UUID> participantIds) implements Definition {
        public Season {
            participantIds = participantIds == null ? List.of() : List.copyOf(participantIds);
        }
    }

    record Participant(ParticipantType type, List<UUID> rosterIds) implements Definition {
        public Participant {
            rosterIds = rosterIds == null ? List.of() : List.copyOf(rosterIds);
        }
    }

    enum ParticipantType {
        TEAM,
        INDIVIDUAL
    }

    /** What a score counts. */
    record Scoring(String unit, ValueKind value) {}

    /**
     * A part of a contest.
     *
     * @param parent the code of the enclosing period, or null
     * @param ordinal the position among its siblings, or null where the sport does not order them
     * @param clock whether time is measured inside it
     */
    record Period(String code, String parent, Integer ordinal, ClockBasis clock) {}

    /**
     * A game-event type or a statistic: taxonomy, never an observation.
     *
     * @param unit required for a decimal value
     * @param periods the codes of the periods it may be measured in; empty means the whole contest only
     */
    record Measure(String code, Subject subject, ValueKind value, String unit, List<String> periods) {
        public Measure {
            periods = periods == null ? List.of() : List.copyOf(periods);
        }
    }

    enum ClockBasis {
        ELAPSED,
        SEGMENT,
        NONE
    }

    enum Subject {
        EVENT,
        SIDE,
        INDIVIDUAL
    }

    enum ValueKind {
        OCCURRENCE,
        COUNT,
        DECIMAL
    }
}
