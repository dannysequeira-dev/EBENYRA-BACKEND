package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.OneTimeCodes;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.SecretSealer;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.identity.domain.SourceAddress;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** A code of the second factor, judged with the subject row locked, so that parallel guesses count one after another. */
public class SecondFactor {

    private static final Duration FAILURES_KEPT = Duration.ofHours(24);

    private final Factors factors;
    private final PasskeyStore passkeys;
    private final OneTimeCodes codes;
    private final SecretSealer sealer;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Sessions sessions;
    private final Notices notices;
    private final Limits limits;
    private final Clock clock;

    public SecondFactor(
            Factors factors,
            PasskeyStore passkeys,
            OneTimeCodes codes,
            SecretSealer sealer,
            Attempts attempts,
            AttemptKeys keys,
            Sessions sessions,
            Notices notices,
            Limits limits,
            Clock clock) {
        this.factors = factors;
        this.passkeys = passkeys;
        this.codes = codes;
        this.sealer = sealer;
        this.attempts = attempts;
        this.keys = keys;
        this.sessions = sessions;
        this.notices = notices;
        this.limits = limits;
        this.clock = clock;
    }

    enum Result {
        CODE,
        RECOVERY_CODE,
        WRONG,
        LIMITED
    }

    boolean enrolled(UUID subjectId) {
        return level(subjectId) != Assurance.L1;
    }

    /** The highest level that the methods of the subject reach: what a change of a method asks for. */
    Assurance level(UUID subjectId) {
        if (!passkeys.of(subjectId).isEmpty()) {
            return Assurance.L3;
        }
        return factors.confirmed(subjectId).isPresent() ? Assurance.L2 : Assurance.L1;
    }

    /** A password changed with a second factor ends what was counted. */
    void forget(UUID subjectId) {
        attempts.forgiveFactorFailures(subjectCounter(subjectId));
    }

    /**
     * @param sessionId null at sign-in, where failures count for the subject over all sources; otherwise the session,
     *     which has a counter of its own so that attempts from outside cannot end the work of someone signed in
     * @param device the digest of a known browser, or null
     */
    Result check(Call call, Subjects.Subject subject, UUID sessionId, String code, String recovery, String device) {
        Instant now = clock.instant();
        Instant since = now.minus(FAILURES_KEPT);
        String source = keys.of("source|" + call.network());
        String counter = sessionId == null ? subjectCounter(subject.id()) : keys.of("session|" + sessionId);
        int limit = sessionId == null ? Throttle.FACTOR_LIMIT : Throttle.SESSION_FACTOR_LIMIT;
        String aggregate = keys.of("aggregate|" + SourceAddress.coarse(call.source()));
        attempts.lock(source);
        String known = device;
        if (known != null && attempts.factorFailuresOfDevice(known, since) >= Throttle.DEVICE_LIMIT) {
            sessions.forgetDevice(known);
            known = null;
        }
        int failures = attempts.factorFailures(counter, since);
        if (known == null
                && (failures >= limit
                        || attempts.failuresOfSource(source, now.minus(Throttle.WINDOW)) >= limits.sourceFailures()
                        || attempts.failuresOfNet(aggregate, now.minus(Throttle.WINDOW))
                                >= limits.aggregateFailures())) {
            attempts.countRefusal("FACTOR_LIMIT", now);
            return Result.LIMITED;
        }
        boolean right = recovery != null
                ? factors.useCode(
                        subject.id(), Digests.sha256Hex(recovery.trim().toUpperCase(Locale.ROOT)), now)
                : matches(subject.id(), code, now);
        UUID id = UUID.randomUUID();
        attempts.reserve(new Attempts.Reservation(
                id, "FACTOR", keys.of("realm|" + subject.realmId()), counter, source, aggregate, known, now));
        attempts.resolve(id, right ? "SUCCEEDED" : "FAILED");
        if (right) {
            return recovery != null ? Result.RECOVERY_CODE : Result.CODE;
        }
        if (sessionId == null && failures + 1 == limit) {
            notices.queue(subject.id(), Mailer.Kind.SECOND_FACTOR_LIMIT, null, 0, now);
        }
        return Result.WRONG;
    }

    /** A step of the factor is used once. */
    private boolean matches(UUID subjectId, String code, Instant now) {
        Optional<SecretSealer.Sealed> sealed = factors.confirmed(subjectId);
        if (sealed.isEmpty() || code == null) {
            return false;
        }
        var step = codes.step(sealer.open(sealed.get(), subjectId), code, now);
        return step.isPresent() && factors.useStep(subjectId, step.getAsLong());
    }

    private String subjectCounter(UUID subjectId) {
        return keys.of("factor|" + subjectId);
    }
}
