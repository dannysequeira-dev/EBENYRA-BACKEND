package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Blocklist;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.identity.domain.PasswordRules;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Sign-in with a local password and a second factor, authentication again within a session, and the own password. */
public class SignIn {

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Directory directory;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Attempts attempts;
    private final PasswordHasher hasher;
    private final Secrets secrets;
    private final Blocklist blocklist;
    private final Notices notices;
    private final PasswordChecks checks;
    private final SecondFactor secondFactor;
    private final Openings openings;
    private final SessionService sessionService;
    private final Records records;
    private final Clock clock;
    private final Redemptions redemptions;

    public SignIn(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            PasswordHasher hasher,
            Secrets secrets,
            Blocklist blocklist,
            Notices notices,
            PasswordChecks checks,
            SecondFactor secondFactor,
            Openings openings,
            SessionService sessionService,
            Records records,
            Clock clock,
            Redemptions redemptions) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.directory = directory;
        this.subjects = subjects;
        this.sessions = sessions;
        this.attempts = attempts;
        this.hasher = hasher;
        this.secrets = secrets;
        this.blocklist = blocklist;
        this.notices = notices;
        this.checks = checks;
        this.secondFactor = secondFactor;
        this.openings = openings;
        this.sessionService = sessionService;
        this.records = records;
        this.clock = clock;
        this.redemptions = redemptions;
    }

    public record Changed(String handle) {}

    private record Outcome<T>(T value, Problem refusal) {}

    /**
     * @param host null on the staff host
     * @param deviceToken of a browser that signed in before; it gives no authority
     * @param previousHandle a handle that the browser holds; it ends with this sign-in
     */
    public Openings.SignedIn signIn(
            Call call, String host, String email, String password, String deviceToken, String previousHandle) {
        epochs.requireOpen();
        Place place = Place.of(directory, host);
        if (place.access() != null && !place.access().signInWith("local")) {
            throw Refusals.notAllowed();
        }
        String name = LoginName.of(email).value();
        String normalized = PasswordRules.normalize(password);
        String device = deviceToken == null ? null : Digests.sha256Hex(deviceToken);
        PasswordChecks.Check check = checks.check(call, place, name, normalized, device);
        String upgraded = check.matched() && hasher.outdated(check.hash()) ? upgrade(normalized, place, check) : null;
        Openings.Browser browser = new Openings.Browser(previousHandle, deviceToken, check.knownDevice());
        return answer(transaction.call(() -> finish(call, place, check, upgraded, browser)));
    }

    /** The second step: a code of the factor, or a recovery code, which opens the enrolment only. */
    public Openings.SignedIn completeFactor(
            Call call,
            String host,
            String challenge,
            String code,
            String recoveryCode,
            String deviceToken,
            String previousHandle) {
        epochs.requireOpen();
        Place place = Place.of(directory, host);
        call.network();
        String digest = Digests.sha256Hex(String.valueOf(challenge));
        String device = deviceToken == null ? null : Digests.sha256Hex(deviceToken);
        return answer(transaction.call(() -> {
            long epoch = epochs.admit();
            if (redemptions.exhausted(call)) {
                return new Outcome<>(null, Refusals.tryLater());
            }
            Instant now = clock.instant();
            Optional<Subjects.Token> token = subjects.findToken(digest, "FACTOR", epoch, now)
                    .filter(found -> Objects.equals(found.host(), place.host()));
            Optional<Subjects.Subject> found = token.flatMap(value -> subjects.lock(value.subjectId()))
                    .filter(subject -> subject.state() == SubjectState.ACTIVE)
                    .filter(subject ->
                            subject.credentialVersion() == token.get().credentialVersion());
            // Read again under the lock: a challenge opens one session.
            if (found.isEmpty()
                    || subjects.findToken(digest, "FACTOR", epoch, now).isEmpty()) {
                redemptions.failed(call, "TOKEN_INVALID");
                return new Outcome<>(null, Refusals.token());
            }
            Subjects.Subject subject = found.get();
            boolean known = device != null && sessions.knownDevice(device, subject.id(), place.host(), now);
            SecondFactor.Result result =
                    secondFactor.check(call, subject, null, code, recoveryCode, known ? device : null);
            // A limited answer is counted by the limit itself: it writes no audit row, however often it is asked.
            if (result == SecondFactor.Result.LIMITED) {
                return new Outcome<>(null, Refusals.tryLater());
            }
            if (result == SecondFactor.Result.WRONG) {
                records.anonymous(call, epoch, subject.realmId(), subject.id(), "session.open", false, "FACTOR_WRONG");
                return new Outcome<>(null, Refusals.code());
            }
            subjects.consumeToken(digest, "FACTOR", epoch, now);
            return new Outcome<>(
                    openings.open(
                            call,
                            place,
                            subject,
                            Assurance.L2,
                            result == SecondFactor.Result.RECOVERY_CODE,
                            epoch,
                            new Openings.Browser(previousHandle, deviceToken, known),
                            result.name()),
                    null);
        }));
    }

    private static <T> T answer(Outcome<T> outcome) {
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
        return outcome.value();
    }

    /** A busy hasher postpones the upgrade; it never refuses a right password. */
    private String upgrade(String password, Place place, PasswordChecks.Check check) {
        try {
            return hasher.hash(
                    password, place.audience(), check.subject().orElseThrow().realmId());
        } catch (Problem busy) {
            return null;
        }
    }

    private Outcome<Openings.SignedIn> finish(
            Call call, Place place, PasswordChecks.Check check, String upgraded, Openings.Browser browser) {
        long epoch = epochs.admit();
        Instant now = clock.instant();
        Optional<Subjects.Subject> locked = check.subject().flatMap(found -> subjects.lock(found.id()));
        // The password must still be the one that was verified.
        boolean valid = check.matched()
                && locked.isPresent()
                && locked.get().state() == SubjectState.ACTIVE
                && locked.get().credentialVersion() == check.subject().get().credentialVersion();
        attempts.resolve(check.attemptId(), valid ? "SUCCEEDED" : "FAILED");
        if (!valid) {
            if (locked.isEmpty()) {
                attempts.countRefusal("UNKNOWN_NAME", now);
            } else {
                Subjects.Subject subject = locked.get();
                records.anonymous(
                        call,
                        epoch,
                        subject.realmId(),
                        subject.id(),
                        "session.open",
                        false,
                        check.matched() ? "STATE_" + subject.state() : "WRONG_PASSWORD");
            }
            return new Outcome<>(null, Refusals.signIn());
        }
        Subjects.Subject subject = locked.get();
        if (upgraded != null) {
            subjects.rehash(subject.id(), check.hash(), upgraded);
        }
        Optional<Openings.SignedIn> opened =
                openings.afterFirstFactor(call, place, subject, epoch, browser, "PASSWORD");
        if (opened.isEmpty()) {
            records.anonymous(call, epoch, subject.realmId(), subject.id(), "session.open", false, "FACTOR_REQUIRED");
            return new Outcome<>(null, Refusals.notAllowed());
        }
        return new Outcome<>(opened.get(), null);
    }

    /** Authentication again, with everything that the subject has; the handle is replaced. */
    public Changed stepUp(Call call, String handle, String host, String password, String code) {
        epochs.requireOpen();
        Place place = Place.of(directory, host);
        SessionService.Live live = live(handle, place);
        PasswordChecks.Check check =
                checks.inSession(call, place, live.session().id(), live.subject(), PasswordRules.normalize(password));
        String rotated = secrets.next();
        return answer(transaction.call(() -> {
            Optional<SessionService.Live> found =
                    sessionService.authenticate(handle, place.host(), Optional.ofNullable(place.access()));
            boolean valid = found.isPresent()
                    && check.matched()
                    && found.get().subject().id().equals(check.subject().get().id())
                    && found.get().subject().credentialVersion()
                            == check.subject().get().credentialVersion();
            attempts.resolve(check.attemptId(), valid ? "SUCCEEDED" : "FAILED");
            if (found.isEmpty()) {
                return new Outcome<Changed>(null, Refusals.session());
            }
            Subjects.Subject subject = found.get().subject();
            long epoch = found.get().epoch();
            UUID session = found.get().session().id();
            if (!valid) {
                records.refused(call, epoch, subject.realmId(), subject.id(), "session.step-up", "WRONG_PASSWORD");
                return new Outcome<Changed>(null, Refusals.signIn());
            }
            Assurance level = Assurance.L1;
            if (secondFactor.enrolled(subject.id())) {
                SecondFactor.Result result = secondFactor.check(call, subject, session, code, null, null);
                if (result != SecondFactor.Result.CODE) {
                    records.refused(
                            call, epoch, subject.realmId(), subject.id(), "session.step-up", "FACTOR_" + result);
                    return new Outcome<Changed>(
                            null, result == SecondFactor.Result.LIMITED ? Refusals.tryLater() : Refusals.code());
                }
                level = Assurance.L2;
            }
            sessions.rotateHandle(session, Digests.sha256Hex(rotated));
            sessions.reauthenticated(session, level, clock.instant());
            records.done(call, epoch, subject.realmId(), subject.id(), "session.step-up", level.name());
            return new Outcome<>(new Changed(rotated), null);
        }));
    }

    /** The current password, and with a second factor a recent step-up, authorize this change. */
    public Changed changePassword(Call call, String handle, String host, String current, String next) {
        epochs.requireOpen();
        Place place = Place.of(directory, host);
        SessionService.Live live = live(handle, place);
        Assurance needed =
                transaction.call(() -> secondFactor.level(live.subject().id()));
        if (needed != Assurance.L1) {
            sessionService.requireRecent(live, needed);
        }
        LoginName name = new LoginName(live.subject().email());
        String replacement = PasswordRules.normalize(next);
        PasswordRules.require(replacement, place.audience(), name);
        if (blocklist.contains(replacement.toLowerCase(Locale.ROOT))) {
            throw PasswordRules.refused();
        }
        PasswordChecks.Check check =
                checks.inSession(call, place, live.session().id(), live.subject(), PasswordRules.normalize(current));
        String hash = check.matched()
                ? hasher.hash(replacement, place.audience(), live.subject().realmId())
                : null;
        String rotated = secrets.next();
        boolean done = transaction.call(() -> applyChange(call, handle, place, check, hash, rotated));
        if (!done) {
            throw Refusals.signIn();
        }
        return new Changed(rotated);
    }

    private SessionService.Live live(String handle, Place place) {
        return transaction
                .call(() -> sessionService.authenticate(handle, place.host(), Optional.ofNullable(place.access())))
                .orElseThrow(Refusals::session);
    }

    private boolean applyChange(
            Call call, String handle, Place place, PasswordChecks.Check check, String hash, String rotated) {
        Optional<SessionService.Live> found =
                sessionService.authenticate(handle, place.host(), Optional.ofNullable(place.access()));
        boolean valid = found.isPresent()
                && check.matched()
                && found.get().subject().id().equals(check.subject().get().id())
                && found.get().subject().credentialVersion()
                        == check.subject().get().credentialVersion();
        attempts.resolve(check.attemptId(), valid ? "SUCCEEDED" : "FAILED");
        if (found.isEmpty()) {
            return false;
        }
        SessionService.Live live = found.get();
        Subjects.Subject subject = live.subject();
        if (!valid) {
            records.refused(call, live.epoch(), subject.realmId(), subject.id(), "password.change", "WRONG_PASSWORD");
            return false;
        }
        boolean enrolled = secondFactor.enrolled(subject.id());
        if (enrolled) {
            sessionService.requireRecent(live, secondFactor.level(subject.id()));
            secondFactor.forget(subject.id());
        }
        Instant now = clock.instant();
        subjects.storePassword(subject.id(), hash, null, now);
        subjects.voidTokens(subject.id());
        sessions.forgetDevices(subject.id());
        int ended = sessions.endAll(subject.id(), live.session().id(), "CREDENTIAL_CHANGED", now);
        sessions.rotateHandle(live.session().id(), Digests.sha256Hex(rotated));
        long version = subjects.change(subject.id(), subject.state());
        records.fact(call, live.epoch(), "CredentialChanged", subject.id(), version, Map.of("method", "password"));
        records.fact(
                call,
                live.epoch(),
                "SessionsRevoked",
                subject.id(),
                version,
                Map.of("reason", "CREDENTIAL_CHANGED", "count", Integer.toString(ended)));
        records.done(call, live.epoch(), subject.realmId(), subject.id(), "password.change", "PASSWORD");
        notices.queue(subject.id(), Mailer.Kind.PASSWORD_CHANGED, place.host(), 1, now);
        return true;
    }
}
