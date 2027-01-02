package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.identity.domain.SourceAddress;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * One attempt with a password. The reservation is committed before any hashing, so that parallel guesses cannot pass
 * the limits, and the caller resolves it in the transaction of its effect.
 */
public class PasswordChecks {

    /** @param subject empty for an unknown name, which is treated in the same way up to the answer */
    record Check(
            UUID attemptId, Optional<Subjects.Subject> subject, String hash, boolean matched, boolean knownDevice) {}

    private record Reserved(
            UUID attemptId,
            Optional<Subjects.Subject> subject,
            String hash,
            boolean knownDevice,
            Duration slowdown,
            boolean refused) {}

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final PasswordHasher hasher;
    private final Limits limits;
    private final Clock clock;

    public PasswordChecks(
            UnitOfWork transaction,
            EpochGate epochs,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            AttemptKeys keys,
            PasswordHasher hasher,
            Limits limits,
            Clock clock) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.subjects = subjects;
        this.sessions = sessions;
        this.attempts = attempts;
        this.keys = keys;
        this.hasher = hasher;
        this.limits = limits;
        this.clock = clock;
    }

    Check check(Call call, Place place, String email, String password, String deviceDigest) {
        String network = call.network();
        String address = call.source();
        Reserved reserved = transaction.call(() -> reserve(network, address, place, email, deviceDigest));
        pause(reserved.slowdown());
        return verify(place, password, reserved);
    }

    private Check verify(Place place, String password, Reserved reserved) {
        if (reserved.refused()) {
            throw Refusals.tryLater();
        }
        boolean matched;
        try {
            matched = hasher.matches(password, reserved.hash(), place.audience(), realmOf(place));
        } catch (RuntimeException busy) {
            transaction.run(() -> attempts.resolve(reserved.attemptId(), "VOID"));
            throw busy;
        }
        return new Check(
                reserved.attemptId(),
                reserved.subject(),
                reserved.hash(),
                matched && reserved.subject().isPresent(),
                reserved.knownDevice());
    }

    private static UUID realmOf(Place place) {
        return place.audience() == Audience.PLAYER ? place.access().realmId() : null;
    }

    private Reserved reserve(String network, String address, Place place, String email, String deviceDigest) {
        epochs.admit();
        Instant now = clock.instant();
        Instant since = now.minus(Throttle.WINDOW);
        Subjects.Realm realm = place.realm(subjects);
        String realmKey = keys.of("realm|" + realm.id());
        String name = keys.of("name|" + realm.id() + "|" + email);
        String source = keys.of("source|" + network);
        // Always the source first, then the name.
        attempts.lock(source);
        attempts.lock(name);
        Optional<Subjects.Subject> subject = subjects.verified(realm.id(), email);
        boolean known = deviceDigest != null
                && subject.isPresent()
                && sessions.knownDevice(deviceDigest, subject.get().id(), place.host(), now);
        if (known
                && attempts.ofDevice(deviceDigest, now.minus(Duration.ofHours(24)))
                                .count()
                        >= Throttle.DEVICE_LIMIT) {
            sessions.forgetDevice(deviceDigest);
            known = false;
        }
        Duration slowdown = Duration.ZERO;
        String aggregate = keys.of("aggregate|" + SourceAddress.coarse(address));
        if (!known) {
            Attempts.Failures pair = attempts.ofPair(name, source, since);
            int ofSource = attempts.failuresOfSource(source, since);
            int ofAggregate = attempts.failuresOfNet(aggregate, since);
            boolean crowded = attempts.failuresOfRealm(realmKey, since) >= limits.realmFailures();
            // A crowded realm refuses those who have failed themselves, never everyone.
            if (Throttle.refused(pair.count(), pair.last(), now)
                    || ofSource >= limits.sourceFailures()
                    || ofAggregate >= limits.aggregateFailures()
                    || (crowded
                            && (ofSource >= Throttle.PRESSURE_SOURCE_FREE
                                    || ofAggregate >= Throttle.PRESSURE_AGGREGATE_FREE))) {
                attempts.countRefusal("DELAYED", now);
                return new Reserved(null, subject, null, false, Duration.ZERO, true);
            }
            slowdown = Throttle.slowdown(attempts.ofName(name, since).count());
            if (crowded && slowdown.compareTo(Throttle.PRESSURE_DELAY) < 0) {
                slowdown = Throttle.PRESSURE_DELAY;
            }
        }
        UUID id = UUID.randomUUID();
        attempts.reserve(new Attempts.Reservation(
                id, "PASSWORD", realmKey, name, source, aggregate, known ? deviceDigest : null, now));
        String hash =
                subject.flatMap(found -> subjects.passwordHash(found.id())).orElse(null);
        return new Reserved(id, subject, hash, known, slowdown, false);
    }

    /**
     * The password of the subject of a live session. It has a counter of its own, so that guesses from outside never
     * end the work of someone signed in, and it matches only under a verified local name of this very subject.
     */
    Check inSession(Call call, Place place, UUID sessionId, Subjects.Subject subject, String password) {
        call.network();
        Reserved reserved = transaction.call(() -> {
            epochs.admit();
            Instant now = clock.instant();
            String counter = keys.of("session-password|" + sessionId);
            attempts.lock(counter);
            if (attempts.failures("SESSION", counter, now.minus(Throttle.WINDOW)) >= Throttle.SESSION_PASSWORD_LIMIT) {
                attempts.countRefusal("SESSION_PASSWORD", now);
                return new Reserved(null, Optional.empty(), null, false, Duration.ZERO, true);
            }
            UUID id = UUID.randomUUID();
            attempts.reserve(new Attempts.Reservation(id, "SESSION", counter, counter, counter, null, now));
            Optional<Subjects.Subject> owner = subjects.verified(subject.realmId(), subject.email())
                    .filter(found -> found.id().equals(subject.id()));
            String hash =
                    owner.flatMap(found -> subjects.passwordHash(found.id())).orElse(null);
            return new Reserved(id, owner, hash, false, Duration.ZERO, false);
        });
        return verify(place, password, reserved);
    }

    private static void pause(Duration duration) {
        if (duration.isZero()) {
            return;
        }
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw Refusals.tryLater();
        }
    }
}
