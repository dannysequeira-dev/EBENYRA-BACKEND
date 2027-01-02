package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Blocklist;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.InviterAuthority;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.OneTimeCodes;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.SecretSealer;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.identity.domain.PasswordRules;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Invitations of staff (D012-14, A-STF-11). An invitation works once, for its address, and gives nothing before a second
 * factor. The authority of the inviter is asked at the invitation and again at the acceptance. The grants stay pending in
 * the invitation until C3 gives them.
 */
public class StaffInvitations {

    private static final Duration LIFE = Duration.ofHours(72);
    private static final int PER_INVITER = 30;

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final SessionService sessionService;
    private final SecondFactor secondFactor;
    private final SignInMethods methods;
    private final Invitations invitations;
    private final InviterAuthority authority;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Factors factors;
    private final PasskeyStore passkeys;
    private final Federation federation;
    private final OneTimeCodes codes;
    private final SecretSealer sealer;
    private final Secrets secrets;
    private final PasswordHasher hasher;
    private final Blocklist blocklist;
    private final Mailer mailer;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final Records records;
    private final Clock clock;
    private final Redemptions redemptions;
    private final Notices notices;

    public StaffInvitations(
            UnitOfWork transaction,
            EpochGate epochs,
            SessionService sessionService,
            SecondFactor secondFactor,
            SignInMethods methods,
            Invitations invitations,
            InviterAuthority authority,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            OneTimeCodes codes,
            SecretSealer sealer,
            Secrets secrets,
            PasswordHasher hasher,
            Blocklist blocklist,
            Mailer mailer,
            Attempts attempts,
            AttemptKeys keys,
            Records records,
            Clock clock,
            Redemptions redemptions,
            Notices notices) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.sessionService = sessionService;
        this.secondFactor = secondFactor;
        this.methods = methods;
        this.invitations = invitations;
        this.authority = authority;
        this.subjects = subjects;
        this.sessions = sessions;
        this.factors = factors;
        this.passkeys = passkeys;
        this.federation = federation;
        this.codes = codes;
        this.sealer = sealer;
        this.secrets = secrets;
        this.hasher = hasher;
        this.blocklist = blocklist;
        this.mailer = mailer;
        this.attempts = attempts;
        this.keys = keys;
        this.records = records;
        this.clock = clock;
        this.redemptions = redemptions;
        this.notices = notices;
    }

    public record Invited(UUID invitationId) {}

    public record Prepared(String email, String secret, String uri) {}

    public record Accepted(UUID subjectId, List<String> recoveryCodes) {
        public Accepted {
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

    public Invited invite(Call call, String handle, String email, UUID tenantId, List<String> grants) {
        mailer.requireAvailable();
        String name = LoginName.of(email).value();
        if (grants == null
                || grants.isEmpty()
                || grants.size() > 10
                || !grants.stream().allMatch(grant -> grant != null && grant.matches("[A-Z_]{3,64}"))) {
            throw Problem.invalid("GRANTS_INVALID", "The grants are not valid");
        }
        String token = secrets.next();
        UUID id = UUID.randomUUID();
        Outcome<Invited> outcome = sessionService.act(handle, null, SessionService.Use.NORMAL, live -> {
            UUID inviter = live.subject().id();
            Instant now = clock.instant();
            sessionService.requireRecent(live, secondFactor.level(inviter));
            String counter = keys.of("invite|" + inviter);
            attempts.lock(counter);
            if (attempts.requestsOfName("INVITATION", counter, now.minus(Throttle.WINDOW)) >= PER_INVITER) {
                attempts.countRefusal("INVITATIONS", now);
                return new Outcome<>(null, Refusals.tryLater());
            }
            attempts.reserve(
                    new Attempts.Reservation(UUID.randomUUID(), "INVITATION", counter, counter, counter, null, now));
            if (!secondFactor.enrolled(inviter) || !authority.mayInvite(inviter, tenantId, grants)) {
                records.refused(
                        call, live.epoch(), live.subject().realmId(), inviter, "invitation.create", "NO_AUTHORITY");
                return new Outcome<>(null, Refusals.notAllowed());
            }
            invitations.create(
                    new Invitations.Invitation(id, tenantId, name, grants, inviter, null),
                    Digests.sha256Hex(token),
                    live.epoch(),
                    now,
                    now.plus(LIFE));
            records.done(call, live.epoch(), live.subject().realmId(), inviter, "invitation.create", "DONE");
            return new Outcome<>(new Invited(id), null);
        });
        Invited invited = outcome.get();
        mailer.send(new Mailer.Message(name, Mailer.Kind.INVITED, null, token));
        return invited;
    }

    /** A new factor secret for the invited person, shown before anything exists. */
    public Prepared prepare(Call call, String token) {
        epochs.requireOpen();
        call.network();
        byte[] secret = codes.newSecret();
        Outcome<Prepared> outcome = transaction.call(() -> {
            Optional<Invitations.Invitation> found = waiting(token, epochs.admit());
            if (found.isEmpty()) {
                return new Outcome<>(null, Refusals.token());
            }
            Invitations.Invitation invitation = found.get();
            invitations.prepare(invitation.id(), sealer.seal(secret, invitation.id()));
            String text = codes.text(secret);
            return new Outcome<>(
                    new Prepared(invitation.email(), text, "otpauth://totp/EBENYRA?issuer=EBENYRA&secret=" + text),
                    null);
        });
        return outcome.get();
    }

    /**
     * Makes the subject active with a password and a second factor at once. An invitation of the bootstrap for an address
     * that staff already use replaces every method of that subject.
     */
    public Accepted accept(Call call, String token, String password, String code) {
        epochs.requireOpen();
        call.network();
        String normalized = PasswordRules.normalize(password);
        // Judged before the hash, so that a token that is not real costs nothing.
        Outcome<Invitations.Invitation> judged = transaction.call(() -> {
            long epoch = epochs.admit();
            if (redemptions.exhausted(call)) {
                return new Outcome<>(null, Refusals.tryLater());
            }
            Optional<Invitations.Invitation> found = waiting(token, epoch);
            if (found.isEmpty()) {
                redemptions.failed(call, "TOKEN_INVALID");
                return new Outcome<>(null, Refusals.token());
            }
            return new Outcome<>(found.get(), null);
        });
        Invitations.Invitation seen = judged.get();
        PasswordRules.require(normalized, Audience.STAFF, new LoginName(seen.email()));
        if (blocklist.contains(normalized.toLowerCase(Locale.ROOT))) {
            throw PasswordRules.refused();
        }
        String hash = hasher.hash(normalized, Audience.STAFF, null);
        Outcome<Accepted> outcome = transaction.call(() -> apply(call, token, hash, code));
        return outcome.get();
    }

    private Outcome<Accepted> apply(Call call, String token, String hash, String code) {
        long epoch = epochs.admit();
        if (redemptions.exhausted(call)) {
            return new Outcome<>(null, Refusals.tryLater());
        }
        Instant now = clock.instant();
        Optional<Invitations.Invitation> found = waiting(token, epoch);
        if (found.isEmpty()) {
            return new Outcome<>(null, Refusals.token());
        }
        Invitations.Invitation invitation = found.get();
        Subjects.Realm realm = subjects.staffRealm();
        if (!invitation.bootstrap()
                && !authority.mayInvite(invitation.inviter(), invitation.tenantId(), invitation.grants())) {
            invitations.voided(invitation.id(), now);
            records.anonymous(call, epoch, realm.id(), null, "invitation.accept", false, "NO_AUTHORITY");
            return new Outcome<>(null, Refusals.token());
        }
        Optional<Subjects.Subject> existing =
                subjects.verified(realm.id(), invitation.email()).flatMap(subject -> subjects.lock(subject.id()));
        if (existing.isPresent() && !invitation.bootstrap()) {
            return new Outcome<>(null, Problem.conflict("SIGN_IN_TO_ACCEPT", "Sign in to accept this invitation"));
        }
        if (existing.isPresent()
                && existing.get().state() != SubjectState.ACTIVE
                && existing.get().state() != SubjectState.RECOVERY_HOLD) {
            records.anonymous(call, epoch, realm.id(), existing.get().id(), "invitation.accept", false, "STATE");
            return new Outcome<>(null, Refusals.token());
        }
        byte[] secret = invitation.secret() == null ? null : sealer.open(invitation.secret(), invitation.id());
        OptionalLong step = secret == null ? OptionalLong.empty() : codes.step(secret, String.valueOf(code), now);
        if (step.isEmpty()) {
            redemptions.failed(call, "FACTOR_WRONG");
            return new Outcome<>(null, Refusals.code());
        }
        UUID id = existing.map(Subjects.Subject::id).orElseGet(UUID::randomUUID);
        int ended = 0;
        if (existing.isEmpty()) {
            subjects.createPending(id, realm.id(), invitation.email(), now, now.plus(LIFE));
            subjects.verifyName(id, now);
        } else {
            federation.linked(id).forEach(identity -> federation.unlink(identity.id(), id));
            passkeys.dropAll(id);
            factors.drop(id);
            ended = sessions.endAll(id, null, "CREDENTIAL_CHANGED", now);
            sessions.forgetDevices(id);
            subjects.voidTokens(id);
        }
        subjects.storePassword(id, hash, null, now);
        factors.savePending(id, sealer.seal(secret, id));
        factors.confirm(id, step.getAsLong(), now);
        List<String> recovery = methods.newRecoveryCodes(id);
        long version = subjects.change(id, SubjectState.ACTIVE);
        invitations.accepted(invitation.id(), id, now);
        records.fact(
                call,
                epoch,
                existing.isEmpty() ? "IdentityCreated" : "CredentialChanged",
                id,
                version,
                Map.of("method", "invitation"));
        if (existing.isPresent()) {
            records.fact(
                    call,
                    epoch,
                    "SessionsRevoked",
                    id,
                    version,
                    Map.of("reason", "CREDENTIAL_CHANGED", "count", Integer.toString(ended)));
            notices.queue(id, Mailer.Kind.METHOD_CHANGED, null, 1, now);
        }
        records.done(call, epoch, realm.id(), id, "invitation.accept", invitation.bootstrap() ? "BOOTSTRAP" : "STAFF");
        return new Outcome<>(new Accepted(id, recovery), null);
    }

    /** A person who is staff already signs in and accepts; no second subject is made. */
    public void acceptSignedIn(Call call, String handle, String token) {
        Optional<Problem> refusal = sessionService.act(handle, null, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            Instant now = clock.instant();
            sessionService.requireRecent(live, secondFactor.level(subject.id()));
            Optional<Invitations.Invitation> found = waiting(token, live.epoch())
                    .filter(invitation ->
                            !invitation.bootstrap() && invitation.email().equals(subject.email()));
            if (found.isEmpty()) {
                return Optional.of(Refusals.token());
            }
            Invitations.Invitation invitation = found.get();
            if (!secondFactor.enrolled(subject.id())
                    || !authority.mayInvite(invitation.inviter(), invitation.tenantId(), invitation.grants())) {
                invitations.voided(invitation.id(), now);
                records.refused(
                        call, live.epoch(), subject.realmId(), subject.id(), "invitation.accept", "NO_AUTHORITY");
                return Optional.of(Refusals.token());
            }
            invitations.accepted(invitation.id(), subject.id(), now);
            records.done(call, live.epoch(), subject.realmId(), subject.id(), "invitation.accept", "EXISTING");
            return Optional.empty();
        });
        refusal.ifPresent(problem -> {
            throw problem;
        });
    }

    private Optional<Invitations.Invitation> waiting(String token, long epoch) {
        return invitations.waiting(Digests.sha256Hex(String.valueOf(token)), epoch, clock.instant());
    }
}
