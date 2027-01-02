package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Blocklist;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.Limits;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.identity.domain.PasswordRules;
import com.ebenyra.identity.domain.SourceAddress;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * Registration, verification and recovery by mail. A request answers the same whether the name exists or not and does
 * one password hash in both cases. Nothing that was set before the verification counts.
 */
public class Onboarding {

    private static final Duration VERIFY_LIFE = Duration.ofHours(1);
    private static final Duration RECOVER_LIFE = Duration.ofMinutes(15);
    private static final Duration PENDING_LIFE = Duration.ofHours(72);
    private static final String EQUAL_WORK = "work of comparable cost for every name";

    private record Outcome<T>(T value, Problem refusal) {}

    private record Admission(boolean refused, boolean nameExhausted) {}

    private Admission admit(String kind, String network, String address, Place place, String name) {
        epochs.admit();
        Instant now = clock.instant();
        Instant since = now.minus(Throttle.WINDOW);
        Subjects.Realm realm = place.realm(subjects);
        String realmKey = keys.of("realm|" + realm.id());
        String nameKey = keys.of("name|" + realm.id() + "|" + name);
        String source = keys.of("source|" + network);
        attempts.lock(source);
        attempts.lock(nameKey);
        String aggregate = keys.of("aggregate|" + SourceAddress.coarse(address));
        int ofSource = attempts.requestsOfSource(kind, source, since);
        // A crowded realm refuses those who asked for much, never everyone.
        if (ofSource >= Throttle.MAILS_PER_SOURCE
                || (attempts.requestsOfRealm(kind, realmKey, since) >= limits.realmRequests()
                        && (ofSource >= Throttle.PRESSURE_SOURCE_FREE
                                || attempts.requestsOfNet(kind, aggregate, since)
                                        >= Throttle.PRESSURE_AGGREGATE_FREE))) {
            attempts.countRefusal("MAIL_LIMIT", now);
            return new Admission(true, false);
        }
        boolean exhausted = attempts.requestsOfName(kind, nameKey, since) >= Throttle.MAILS_PER_NAME;
        if (exhausted) {
            attempts.countRefusal("MAIL_NAME", now);
        }
        // Over the limit of a name the request still counts for its source, and no longer for the name.
        attempts.reserve(new Attempts.Reservation(
                UUID.randomUUID(), kind, realmKey, exhausted ? source : nameKey, source, aggregate, null, now));
        return new Admission(false, exhausted);
    }

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final Directory directory;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Attempts attempts;
    private final PasswordHasher hasher;
    private final Secrets secrets;
    private final Blocklist blocklist;
    private final Mailer mailer;
    private final Records records;
    private final Notices notices;
    private final AttemptKeys keys;
    private final Limits limits;
    private final Clock clock;
    private final Redemptions redemptions;
    private final String termsVersion;

    public Onboarding(
            UnitOfWork transaction,
            EpochGate epochs,
            Directory directory,
            Subjects subjects,
            Sessions sessions,
            Attempts attempts,
            PasswordHasher hasher,
            Secrets secrets,
            Blocklist blocklist,
            Mailer mailer,
            Records records,
            Notices notices,
            AttemptKeys keys,
            Limits limits,
            Clock clock,
            String termsVersion,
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
        this.mailer = mailer;
        this.records = records;
        this.notices = notices;
        this.keys = keys;
        this.limits = limits;
        this.clock = clock;
        this.termsVersion = termsVersion;
        this.redemptions = redemptions;
    }

    /** Players only: staff cannot register, they are invited. */
    public void register(Call call, String host, String email) {
        request(call, host, email, true, (realm, name) -> {
            Optional<Subjects.Subject> verified = subjects.verified(realm.id(), name);
            if (verified.isPresent()) {
                return new Mailer.Message(name, Mailer.Kind.ALREADY_REGISTERED, host, null);
            }
            long epoch = epochs.admit();
            Instant now = clock.instant();
            Subjects.Subject pending = subjects.pending(realm.id(), name).orElseGet(() -> {
                subjects.createPending(UUID.randomUUID(), realm.id(), name, now, now.plus(PENDING_LIFE));
                return subjects.pending(realm.id(), name).orElseThrow();
            });
            subjects.renewPending(pending.id(), now.plus(PENDING_LIFE));
            String token = token("VERIFY", pending, epoch, now.plus(VERIFY_LIFE));
            records.anonymous(call, epoch, realm.id(), pending.id(), "registration.request", true, "MAIL");
            return new Mailer.Message(name, Mailer.Kind.VERIFY, host, token);
        });
    }

    /** Also for staff, on their host. A locked, disabled or held subject gets the usual answer and nothing changes. */
    public void requestRecovery(Call call, String host, String email) {
        request(call, host, email, false, (realm, name) -> {
            long epoch = epochs.admit();
            Optional<Subjects.Subject> subject =
                    subjects.verified(realm.id(), name).filter(found -> found.state() == SubjectState.ACTIVE);
            if (subject.isEmpty()) {
                attempts.countRefusal("NO_RECOVERY", clock.instant());
                return null;
            }
            String token =
                    token("RECOVER", subject.get(), epoch, clock.instant().plus(RECOVER_LIFE));
            records.anonymous(call, epoch, realm.id(), subject.get().id(), "recovery.request", true, "MAIL");
            return new Mailer.Message(name, Mailer.Kind.RECOVER, host, token);
        });
    }

    private String token(String purpose, Subjects.Subject subject, long epoch, Instant until) {
        String token = secrets.next();
        subjects.createToken(
                Digests.sha256Hex(token), purpose, subject.id(), subject.credentialVersion(), epoch, until);
        return token;
    }

    private void request(
            Call call,
            String host,
            String email,
            boolean registering,
            BiFunction<Subjects.Realm, String, Mailer.Message> work) {
        epochs.requireOpen();
        mailer.requireAvailable();
        Place place = Place.of(directory, host);
        if (place.access() == null ? registering : !allowed(place, registering)) {
            throw Refusals.notAllowed();
        }
        String name = LoginName.of(email).value();
        String network = call.network();
        // Registration and recovery have budgets of their own.
        String kind = registering ? "REGISTRATION" : "RECOVERY";
        // Committed before the hashing, for every name alike.
        Admission admission = transaction.call(() -> admit(kind, network, call.source(), place, name));
        if (admission.refused()) {
            throw Refusals.tryLater();
        }
        hasher.matches(
                EQUAL_WORK,
                null,
                place.audience(),
                place.access() == null ? null : place.access().realmId());
        Outcome<Mailer.Message> outcome = transaction.call(() -> {
            epochs.admit();
            if (admission.nameExhausted()) {
                return new Outcome<>(null, null);
            }
            return new Outcome<>(work.apply(place.realm(subjects), name), null);
        });
        if (outcome.value() != null) {
            mailer.send(outcome.value());
        }
    }

    private static boolean allowed(Place place, boolean registering) {
        return registering
                ? place.access().registration("local")
                : place.access().signInWith("local");
    }

    /** The password is chosen by whoever holds the mailbox, in the browser that opened the link. */
    public void verify(Call call, String host, String token, String password, boolean acceptTerms) {
        if (!acceptTerms) {
            throw Problem.invalid("TERMS_NOT_ACCEPTED", "The terms must be accepted");
        }
        redeem(call, host, token, password, "VERIFY", SubjectState.PENDING, "registration.verify");
    }

    /** By itself it never satisfies a second factor; every session ends. */
    public void completeRecovery(Call call, String host, String token, String password) {
        redeem(call, host, token, password, "RECOVER", SubjectState.ACTIVE, "recovery.complete");
    }

    private void redeem(
            Call call,
            String host,
            String token,
            String password,
            String purpose,
            SubjectState expected,
            String operation) {
        epochs.requireOpen();
        call.network();
        Place place = Place.of(directory, host);
        if (place.access() == null ? "VERIFY".equals(purpose) : !allowed(place, "VERIFY".equals(purpose))) {
            throw Refusals.notAllowed();
        }
        String normalized = PasswordRules.normalize(password);
        String digest = Digests.sha256Hex(String.valueOf(token));
        if (transaction.call(() -> redemptions.exhausted(call))) {
            throw Refusals.tryLater();
        }
        // Read first to judge the password, which consumes nothing.
        Optional<Subjects.Subject> holder =
                transaction.call(() -> subjects.findToken(digest, purpose, epochs.admit(), clock.instant())
                        .flatMap(found -> subjects.lock(found.subjectId())));
        String hash = null;
        if (holder.isPresent()) {
            Audience audience = place.audience();
            PasswordRules.require(
                    normalized, audience, new LoginName(holder.get().email()));
            if (blocklist.contains(normalized.toLowerCase(Locale.ROOT))) {
                throw PasswordRules.refused();
            }
            hash = hasher.hash(normalized, audience, holder.get().realmId());
        }
        String encoded = hash;
        Outcome<String> outcome =
                transaction.call(() -> apply(call, place, digest, purpose, expected, operation, encoded));
        if (outcome.refusal() != null) {
            throw outcome.refusal();
        }
    }

    private static final String RECOVERY_PURPOSE = "RECOVER";

    private Outcome<String> apply(
            Call call,
            Place place,
            String digest,
            String purpose,
            SubjectState expected,
            String operation,
            String hash) {
        long epoch = epochs.admit();
        // Again under the lock: parallel redemptions of one source must not pass the limit together.
        if (redemptions.exhausted(call)) {
            return new Outcome<>(null, Refusals.tryLater());
        }
        Instant now = clock.instant();
        Subjects.Realm realm = place.realm(subjects);
        Optional<Subjects.Token> token =
                hash == null ? Optional.empty() : subjects.consumeToken(digest, purpose, epoch, now);
        Optional<Subjects.Subject> found = token.flatMap(value -> subjects.lock(value.subjectId()))
                .filter(subject -> subject.realmId().equals(realm.id()))
                .filter(subject -> subject.state() == expected)
                .filter(subject -> subject.credentialVersion() == token.get().credentialVersion());
        // The unique index on verified names refuses a second winner; only one pending subject exists for a name.
        if (found.isPresent() && expected == SubjectState.PENDING) {
            if (subjects.verified(realm.id(), found.get().email()).isPresent()) {
                found = Optional.empty();
            }
        }
        if (found.isEmpty()) {
            redemptions.failed(call, "TOKEN_INVALID");
            return new Outcome<>(null, Refusals.token());
        }
        Subjects.Subject subject = found.get();
        subjects.storePassword(subject.id(), hash, expected == SubjectState.PENDING ? termsVersion : null, now);
        subjects.voidTokens(subject.id());
        sessions.forgetDevices(subject.id());
        int ended = sessions.endAll(subject.id(), null, "CREDENTIAL_CHANGED", now);
        if (expected == SubjectState.PENDING) {
            subjects.verifyName(subject.id(), now);
        }
        long version = subjects.change(subject.id(), SubjectState.ACTIVE);
        if (expected == SubjectState.PENDING) {
            records.fact(
                    call,
                    epoch,
                    "IdentityCreated",
                    subject.id(),
                    version,
                    Map.of("audience", realm.audience().name()));
        } else {
            records.fact(call, epoch, "CredentialChanged", subject.id(), version, Map.of("method", "password"));
            records.fact(
                    call,
                    epoch,
                    "SessionsRevoked",
                    subject.id(),
                    version,
                    Map.of("reason", "RECOVERY", "count", Integer.toString(ended)));
        }
        records.done(call, epoch, realm.id(), subject.id(), operation, "PASSWORD");
        if (RECOVERY_PURPOSE.equals(purpose)) {
            notices.queue(subject.id(), Mailer.Kind.PASSWORD_CHANGED, place.host(), 1, now);
        }
        return new Outcome<>(subject.email(), null);
    }
}
