package com.ebenyra.marketcatalog.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.marketcatalog.domain.core.valueobjects.FixtureFacts;
import com.ebenyra.marketcatalog.domain.core.valueobjects.ParticipantOptions;
import com.ebenyra.marketcatalog.domain.core.valueobjects.SelectionOption;
import com.ebenyra.marketcatalog.domain.core.valueobjects.TypeSchema;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The selections of a market against the shape of its type and the participants of its fixture. */
public final class Selections {

    public static final int MAX_SELECTIONS = 200;

    private Selections() {}

    /** Each option is of the shape and none is repeated; the list may still be incomplete. */
    public static void requireValid(List<SelectionOption> options, TypeSchema type, FixtureFacts fixture) {
        if (options.size() > MAX_SELECTIONS) {
            throw invalid("Too many selections");
        }
        Set<UUID> allowed = participants(type, fixture);
        Set<String> keys = new HashSet<>();
        for (SelectionOption option : options) {
            boolean known = option.outcome() != null
                    ? option.participantId() == null && type.outcomes().contains(option.outcome())
                    : option.participantId() != null && allowed.contains(option.participantId());
            if (!known) {
                throw invalid("A selection is not of the shape of the type or of the fixture");
            }
            if (!keys.add(option.key())) {
                throw invalid("A selection is listed twice");
            }
        }
    }

    /** Every declared outcome, every side when sides are selections, at least one player when players are. */
    public static void requireComplete(List<SelectionOption> options, TypeSchema type, FixtureFacts fixture) {
        requireValid(options, type, fixture);
        boolean outcomes = type.outcomes().stream()
                .allMatch(outcome -> options.stream().anyMatch(option -> outcome.equals(option.outcome())));
        long participants = options.stream()
                .filter(option -> option.participantId() != null)
                .count();
        boolean complete = outcomes
                && options.size() >= 2
                && (type.participants() != ParticipantOptions.SIDES
                        || participants == fixture.sides().size())
                && (type.participants() != ParticipantOptions.PLAYERS || participants >= 1);
        if (!complete) {
            throw Problem.conflict("INCOMPLETE_MARKET", "The selections of the market are not complete");
        }
    }

    private static Set<UUID> participants(TypeSchema type, FixtureFacts fixture) {
        return switch (type.participants()) {
            case NONE -> Set.of();
            case SIDES -> fixture.sides();
            case PLAYERS -> fixture.players();
        };
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_SELECTION", message);
    }
}
