package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.PasskeyVerifier;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Passkeys of staff, on the staff host only; passkeys of players are deferred (ADR-029). A passkey with user
 * verification is two factors in one and reaches L3.
 */
public class Passkeys {

    private static final Duration CHALLENGE_LIFE = Duration.ofMinutes(5);

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final SessionService sessionService;
    private final SignInMethods methods;
    private final Openings openings;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Factors factors;
    private final PasskeyStore store;
    private final PasskeyVerifier verifier;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Secrets secrets;
    private final Records records;
    private final Clock clock;
    private final Redemptions redemptions;
    private final SecondFactor secondFactor;

    public Passkeys(
            UnitOfWork transaction,
            EpochGate epochs,
            SessionService sessionService,
            SignInMethods methods,
            Openings openings,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore store,
            PasskeyVerifier verifier,
            Attempts attempts,
            AttemptKeys keys,
            Secrets secrets,
            Records records,
            Clock clock,
            Redemptions redemptions,
            SecondFactor secondFactor) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.sessionService = sessionService;
        this.methods = methods;
        this.openings = openings;
        this.subjects = subjects;
        this.sessions = sessions;
        this.factors = factors;
        this.store = store;
        this.verifier = verifier;
        this.attempts = attempts;
        this.keys = keys;
        this.secrets = secrets;
        this.records = records;
        this.clock = clock;
        this.redemptions = redemptions;
        this.secondFactor = secondFactor;
    }

    public record Challenge(String challenge, String rpId, String userHandle) {}

    /** @param recoveryCodes new ones when this is the first second factor, otherwise empty */
    public record Registration(String handle, List<String> recoveryCodes) {
        public Registration {
            recoveryCodes = List.copyOf(recoveryCodes);
        }
    }

    private record Outcome<T>(T value, Problem refusal) {
        T get() {
            if (refusal != null) {
                throw refusal;
            }
            return value;
        }
    }

    public Challenge registration(String handle) {
        requireAvailable();
        String challenge = secrets.next();
        return sessionService.act(handle, null, SessionService.Use.RESTRICTED_TOO, live -> {
            requireRegistration(live);
            UUID subject = live.subject().id();
            store.challenge(
                    Digests.sha256Hex(challenge),
                    "REGISTER",
                    subject,
                    live.epoch(),
                    clock.instant().plus(CHALLENGE_LIFE));
            return new Challenge(challenge, verifier.relyingParty(), subject.toString());
        });
    }

    public Registration register(Call call, String handle, String challenge, String response) {
        requireAvailable();
        String rotated = secrets.next();
        Outcome<Registration> outcome = sessionService.act(handle, null, SessionService.Use.RESTRICTED_TOO, live -> {
            requireRegistration(live);
            Subjects.Subject subject = live.subject();
            Instant now = clock.instant();
            boolean fresh = store.consume(
                    Digests.sha256Hex(String.valueOf(challenge)), "REGISTER", subject.id(), live.epoch(), now);
            Optional<PasskeyVerifier.Registered> registered =
                    fresh ? verifier.register(response, challenge) : Optional.empty();
            boolean first = factors.confirmed(subject.id()).isEmpty()
                    && store.of(subject.id()).isEmpty();
            UUID id = UUID.randomUUID();
            if (registered.isEmpty()
                    || !store.save(
                            id,
                            subject.id(),
                            registered.get().credentialId(),
                            registered.get().data(),
                            registered.get().signCount(),
                            now)) {
                records.refused(call, live.epoch(), subject.realmId(), subject.id(), "passkey.register", "REFUSED");
                return new Outcome<>(null, Refusals.code());
            }
            // Only now, with the new one stored: a refused registration takes nothing away.
            if (live.session().restricted()) {
                store.dropOthers(subject.id(), id);
                factors.drop(subject.id());
                first = true;
            }
            List<String> recovery = first ? methods.newRecoveryCodes(subject.id()) : List.of();
            sessions.rotateHandle(live.session().id(), Digests.sha256Hex(rotated));
            sessions.reauthenticated(live.session().id(), Assurance.L3, now);
            methods.changed(call, live, "CredentialChanged", "passkey", "passkey.register");
            return new Outcome<>(new Registration(rotated, recovery), null);
        });
        return outcome.get();
    }

    /**
     * A passkey is added next to what the subject has, by a session at its current second-factor level. A restricted
     * session came with a recovery code, is at L2 and replaces the factors.
     */
    private void requireRegistration(SessionService.Live live) {
        Assurance current = secondFactor.level(live.subject().id());
        sessionService.requireRecent(
                live, live.session().restricted() && current != Assurance.L1 ? Assurance.L2 : current);
    }

    /** One second factor must remain. */
    public void drop(Call call, String handle, UUID passkeyId) {
        sessionService.act(handle, null, SessionService.Use.NORMAL, live -> {
            UUID subject = live.subject().id();
            sessionService.requireRecent(live, Assurance.L3);
            List<UUID> own = store.of(subject);
            if (!own.contains(passkeyId)) {
                throw Problem.notFound();
            }
            if (own.size() == 1 && factors.confirmed(subject).isEmpty()) {
                throw Problem.conflict("LAST_METHOD", "A second factor must remain");
            }
            store.drop(passkeyId, subject);
            methods.changed(call, live, "CredentialChanged", "passkey", "passkey.remove");
            return Boolean.TRUE;
        });
    }

    /** A challenge for sign-in or for authenticating again; it names nobody. */
    public Challenge assertion(Call call) {
        requireAvailable();
        epochs.requireOpen();
        String source = keys.of("source|" + call.network());
        String challenge = secrets.next();
        boolean taken = transaction.call(() -> {
            long epoch = epochs.admit();
            Instant now = clock.instant();
            attempts.lock(source);
            if (attempts.requestsOfSource("PASSKEY", source, now.minus(Throttle.WINDOW))
                    >= Throttle.STARTS_PER_SOURCE) {
                attempts.countRefusal("PASSKEY_STARTS", now);
                return false;
            }
            attempts.reserve(new Attempts.Reservation(UUID.randomUUID(), "PASSKEY", source, source, source, null, now));
            store.challenge(Digests.sha256Hex(challenge), "ASSERT", null, epoch, now.plus(CHALLENGE_LIFE));
            return true;
        });
        if (!taken) {
            throw Refusals.tryLater();
        }
        return new Challenge(challenge, verifier.relyingParty(), null);
    }

    public Openings.SignedIn signIn(
            Call call, String challenge, String response, String deviceToken, String previousHandle) {
        requireAvailable();
        epochs.requireOpen();
        call.network();
        Outcome<Openings.SignedIn> outcome = transaction.call(() -> {
            long epoch = epochs.admit();
            if (redemptions.exhausted(call)) {
                return new Outcome<>(null, Refusals.tryLater());
            }
            Optional<Subjects.Subject> subject = prove(challenge, response, epoch, null);
            if (subject.isEmpty()) {
                redemptions.failed(call, "PASSKEY_REFUSED");
                return new Outcome<>(null, Refusals.signIn());
            }
            String device = deviceToken == null ? null : Digests.sha256Hex(deviceToken);
            boolean known =
                    device != null && sessions.knownDevice(device, subject.get().id(), null, clock.instant());
            return new Outcome<>(
                    openings.open(
                            call,
                            new Place(null, null),
                            subject.get(),
                            Assurance.L3,
                            false,
                            epoch,
                            new Openings.Browser(previousHandle, deviceToken, known),
                            "PASSKEY"),
                    null);
        });
        return outcome.get();
    }

    /** Authentication again with a passkey; the handle is replaced. */
    public SignIn.Changed stepUp(Call call, String handle, String challenge, String response) {
        requireAvailable();
        String rotated = secrets.next();
        Outcome<SignIn.Changed> outcome = sessionService.act(handle, null, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            if (prove(challenge, response, live.epoch(), subject.id()).isEmpty()) {
                records.refused(
                        call, live.epoch(), subject.realmId(), subject.id(), "session.step-up", "PASSKEY_REFUSED");
                return new Outcome<>(null, Refusals.code());
            }
            sessions.rotateHandle(live.session().id(), Digests.sha256Hex(rotated));
            sessions.reauthenticated(live.session().id(), Assurance.L3, clock.instant());
            records.done(call, live.epoch(), subject.realmId(), subject.id(), "session.step-up", "L3");
            return new Outcome<>(new SignIn.Changed(rotated), null);
        });
        return outcome.get();
    }

    /** The active member of staff whose passkey signed this challenge. The challenge is used up either way. */
    private Optional<Subjects.Subject> prove(String challenge, String response, long epoch, UUID expected) {
        Instant now = clock.instant();
        if (!store.consume(Digests.sha256Hex(String.valueOf(challenge)), "ASSERT", null, epoch, now)) {
            return Optional.empty();
        }
        Optional<PasskeyStore.Passkey> found = verifier.credentialId(response).flatMap(store::byCredential);
        if (found.isEmpty() || (expected != null && !found.get().subjectId().equals(expected))) {
            return Optional.empty();
        }
        Optional<Subjects.Subject> subject = subjects.lock(found.get().subjectId())
                .filter(value -> value.state() == SubjectState.ACTIVE)
                .filter(value -> value.realmId().equals(subjects.staffRealm().id()));
        // Read again under the lock: the counter must still go on from what is stored.
        PasskeyStore.Passkey passkey =
                verifier.credentialId(response).flatMap(store::byCredential).orElse(null);
        if (subject.isEmpty() || passkey == null) {
            return Optional.empty();
        }
        return verifier.verify(response, challenge, passkey.data(), passkey.signCount())
                .filter(count -> store.used(passkey.id(), count))
                .flatMap(count -> subject);
    }

    private void requireAvailable() {
        if (!verifier.available()) {
            throw Refusals.notAllowed();
        }
    }
}
