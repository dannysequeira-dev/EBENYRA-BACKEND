package com.ebenyra.sportscatalog.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** What makes a definition complete and coherent. A draft may be incomplete; only a valid one is activated. */
public final class CatalogRules {

    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_-]{0,63}");
    private static final int MAX_ITEMS = 500;

    private CatalogRules() {}

    public static void requireCode(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw Problem.invalid("INVALID_CODE", "A code is 1 to 64 upper-case letters, digits, '_' or '-'");
        }
    }

    public static void requireName(String name) {
        if (name == null || name.isBlank() || name.length() > 200 || name.indexOf(0) >= 0) {
            throw Problem.invalid("INVALID_NAME", "A name of at most 200 characters is required");
        }
    }

    /** A draft may be incomplete, but it is kept for ever: it is bounded from the start. */
    public static void requireBounded(Definition definition) {
        int total = 0;
        for (Object field : Definitions.fields(definition)) {
            String text = String.valueOf(field);
            if (field instanceof String && (text.length() > 64 || text.indexOf(0) >= 0)) {
                throw invalid("A code or unit is at most 64 characters and holds no NUL");
            }
            total += text.length();
        }
        // Lists are bounded one by one below; together they are bounded too.
        if (total > 200_000) {
            throw invalid("The definition is too large");
        }
        boolean large = switch (definition) {
            case Definition.Sport sport ->
                sport.periods().size() > MAX_ITEMS || tooMany(sport.eventTypes()) || tooMany(sport.statistics());
            case Definition.Competition competition -> false;
            case Definition.Season season -> season.participantIds().size() > MAX_ITEMS;
            case Definition.Participant participant -> participant.rosterIds().size() > MAX_ITEMS;
        };
        if (large) {
            throw invalid("The definition is too large");
        }
    }

    private static boolean tooMany(List<Definition.Measure> measures) {
        return measures.size() > MAX_ITEMS
                || measures.stream().anyMatch(measure -> measure.periods().size() > MAX_ITEMS);
    }

    public static void requireComplete(Definition definition) {
        switch (definition) {
            case Definition.Sport sport -> requireSport(sport);
            case Definition.Competition competition -> {}
            case Definition.Season season -> requireMembers(season.participantIds(), "A participant is listed twice");
            case Definition.Participant participant -> {
                if (participant.type() == null) {
                    throw invalid("A participant is a TEAM or an INDIVIDUAL");
                }
                if (participant.type() == Definition.ParticipantType.INDIVIDUAL
                        && !participant.rosterIds().isEmpty()) {
                    throw invalid("Only a team has a roster");
                }
                requireMembers(participant.rosterIds(), "A roster member is listed twice");
            }
        }
    }

    private static void requireSport(Definition.Sport sport) {
        Definition.Scoring scoring = sport.scoring();
        if (scoring == null || scoring.value() == null) {
            throw invalid("A sport states what its score counts");
        }
        requireCode(scoring.unit());
        if (sport.periods().isEmpty()) {
            throw invalid("A sport states at least one period");
        }
        if (sport.periods().size() > MAX_ITEMS
                || sport.eventTypes().size() > MAX_ITEMS
                || sport.statistics().size() > MAX_ITEMS) {
            throw invalid("The schema is too large");
        }
        Set<String> periods = requirePeriods(sport.periods());
        requireMeasures(sport.eventTypes(), periods, "event type");
        requireMeasures(sport.statistics(), periods, "statistic");
    }

    private static Set<String> requirePeriods(List<Definition.Period> periods) {
        Map<String, Definition.Period> byCode = new HashMap<>();
        for (Definition.Period period : periods) {
            requireCode(period.code());
            if (period.clock() == null) {
                throw invalid("A period states its clock basis");
            }
            if (period.ordinal() != null && period.ordinal() < 1) {
                throw invalid("A period ordinal starts at 1");
            }
            if (byCode.put(period.code(), period) != null) {
                throw invalid("A period code is listed twice");
            }
        }
        Set<String> positions = new HashSet<>();
        for (Definition.Period period : periods) {
            if (period.ordinal() != null && !positions.add(period.parent() + "/" + period.ordinal())) {
                throw invalid("Two sibling periods have the same ordinal");
            }
            Set<String> seen = new HashSet<>();
            for (Definition.Period at = period; at.parent() != null; at = byCode.get(at.parent())) {
                if (!byCode.containsKey(at.parent())) {
                    throw invalid("A period names a parent that the sport does not have");
                }
                if (!seen.add(at.code())) {
                    throw invalid("The period hierarchy has a cycle");
                }
            }
        }
        return byCode.keySet();
    }

    private static void requireMeasures(List<Definition.Measure> measures, Set<String> periods, String what) {
        Set<String> codes = new HashSet<>();
        for (Definition.Measure measure : measures) {
            requireCode(measure.code());
            if (!codes.add(measure.code())) {
                throw invalid("An " + what + " code is listed twice");
            }
            if (measure.subject() == null || measure.value() == null) {
                throw invalid("Every " + what + " states its subject and value kind");
            }
            if (measure.value() == Definition.ValueKind.DECIMAL && measure.unit() == null) {
                throw invalid("A decimal " + what + " states its unit");
            }
            if (measure.unit() != null) {
                requireCode(measure.unit());
            }
            requireDistinct(measure.periods(), "A period is listed twice");
            if (!periods.containsAll(measure.periods())) {
                throw invalid("An " + what + " names a period that the sport does not have");
            }
        }
    }

    private static void requireMembers(List<?> members, String message) {
        if (members.size() > MAX_ITEMS) {
            throw invalid("Too many members are listed");
        }
        requireDistinct(members, message);
    }

    private static void requireDistinct(List<?> values, String message) {
        if (new HashSet<>(values).size() != values.size()) {
            throw invalid(message);
        }
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_DEFINITION", message);
    }
}
