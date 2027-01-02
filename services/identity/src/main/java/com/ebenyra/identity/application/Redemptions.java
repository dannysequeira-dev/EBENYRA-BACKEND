package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Redemptions of a token or proof by somebody who has proven nothing. A refused one is counted per minute and against its
 * source and is never a row of the audit, which nobody can delete; a source with too many of them is not heard. Both
 * calls belong to the transaction of the redemption, which has to commit for the count to stay.
 */
public class Redemptions {

    private static final String KIND = "REDEMPTION";

    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Limits limits;
    private final Clock clock;

    public Redemptions(Attempts attempts, AttemptKeys keys, Limits limits, Clock clock) {
        this.attempts = attempts;
        this.keys = keys;
        this.limits = limits;
        this.clock = clock;
    }

    /** Whether the source failed too often. Parallel redemptions of one source are judged one after another. */
    boolean exhausted(Call call) {
        // A lock of its own, taken before any subject lock: other paths lock the source after the subject.
        attempts.lock(keys.of("redemption|" + call.network()));
        Instant now = clock.instant();
        if (attempts.requestsOfSource(KIND, source(call), now.minus(Throttle.WINDOW)) < limits.sourceFailures()) {
            return false;
        }
        attempts.countRefusal("REDEMPTION_LIMIT", now);
        return true;
    }

    void failed(Call call, String reason) {
        Instant now = clock.instant();
        String source = source(call);
        UUID id = UUID.randomUUID();
        attempts.countRefusal(reason, now);
        attempts.reserve(new Attempts.Reservation(id, KIND, source, source, source, null, now));
        attempts.resolve(id, "FAILED");
    }

    private String source(Call call) {
        return keys.of("source|" + call.network());
    }
}
