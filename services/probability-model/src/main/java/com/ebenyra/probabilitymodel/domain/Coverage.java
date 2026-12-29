package com.ebenyra.probabilitymodel.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * What a distribution is about: one pinned revision of one fixture, one period, one counted statistic and the two
 * sides in their orientation. Nothing outside it is covered.
 */
public record Coverage(
        UUID sportId,
        UUID eventId,
        long eventRevision,
        String periodCode,
        String statisticCode,
        UUID homeParticipantId,
        UUID awayParticipantId,
        Instant validUntil) {

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

    public Coverage {
        if (sportId == null
                || eventId == null
                || homeParticipantId == null
                || awayParticipantId == null
                || validUntil == null) {
            throw invalid("The fixture, the sides and the expiry are required");
        }
        if (homeParticipantId.equals(awayParticipantId)) {
            throw invalid("The two sides must differ");
        }
        if (eventRevision < 1) {
            throw invalid("The pinned event revision starts at 1");
        }
        if (periodCode == null
                || !CODE.matcher(periodCode).matches()
                || statisticCode == null
                || !CODE.matcher(statisticCode).matches()) {
            throw invalid("The period and the statistic are codes such as REGULATION and GOALS");
        }
    }

    private static Problem invalid(String message) {
        return Problem.invalid("INVALID_COVERAGE", message);
    }
}
