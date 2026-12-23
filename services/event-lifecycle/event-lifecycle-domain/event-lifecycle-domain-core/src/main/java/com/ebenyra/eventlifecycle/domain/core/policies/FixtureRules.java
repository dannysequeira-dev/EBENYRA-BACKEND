package com.ebenyra.eventlifecycle.domain.core.policies;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.eventlifecycle.domain.core.valueobjects.Participation;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** The structure of a fixture. No universal number of sides or team size is assumed. */
public final class FixtureRules {

    /** Bounds on what one command makes the service check in the catalog. */
    public static final int MAX_PARTICIPANTS = 32;

    public static final int MAX_REFERENCES = 200;

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._:-]{1,120}");
    private static final Pattern ROLE = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    private FixtureRules() {}

    public static void requireKey(String fixtureKey) {
        if (fixtureKey == null || !KEY.matcher(fixtureKey).matches()) {
            throw invalid("A fixture key of at most 120 letters, digits, '.', '_', ':' or '-' is required");
        }
    }

    public static void requireParticipants(List<Participation> participants) {
        if (participants.isEmpty() || participants.size() > MAX_PARTICIPANTS) {
            throw invalid("A fixture has between 1 and " + MAX_PARTICIPANTS + " participants");
        }
        Set<UUID> seen = new HashSet<>();
        for (Participation participation : participants) {
            if (participation.role() == null
                    || !ROLE.matcher(participation.role()).matches()) {
                throw invalid("Every participant states a role");
            }
            if (!seen.add(participation.participant().id())) {
                throw invalid("A participant is listed twice");
            }
        }
        for (Participation participation : participants) {
            participation.roster().forEach(member -> {
                if (!seen.add(member.id())) {
                    throw invalid("A participant or roster member is listed twice");
                }
            });
        }
        if (seen.size() > MAX_REFERENCES) {
            throw invalid("A fixture names at most " + MAX_REFERENCES + " participants and roster members");
        }
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_FIXTURE", message);
    }
}
