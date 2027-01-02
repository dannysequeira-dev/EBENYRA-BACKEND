package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.OneTimeCodes;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.SecretSealer;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Audience;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The own sign-in methods. Every change needs a recent authentication at the highest level of the subject. */
public class SignInMethods {

    private static final int RECOVERY_CODES = 10;

    private final SessionService sessionService;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Factors factors;
    private final PasskeyStore passkeys;
    private final Federation federation;
    private final OneTimeCodes codes;
    private final SecretSealer sealer;
    private final Secrets secrets;
    private final SecondFactor secondFactor;
    private final Notices notices;
    private final Records records;
    private final Clock clock;

    public SignInMethods(
            SessionService sessionService,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            OneTimeCodes codes,
            SecretSealer sealer,
            Secrets secrets,
            SecondFactor secondFactor,
            Notices notices,
            Records records,
            Clock clock) {
        this.sessionService = sessionService;
        this.subjects = subjects;
        this.sessions = sessions;
        this.factors = factors;
        this.passkeys = passkeys;
        this.federation = federation;
        this.codes = codes;
        this.sealer = sealer;
        this.secrets = secrets;
        this.secondFactor = secondFactor;
        this.notices = notices;
        this.records = records;
        this.clock = clock;
    }

    public record Enrolment(String secret, String uri) {}

    public record Confirmed(String handle, List<String> recoveryCodes) {
        public Confirmed {
            recoveryCodes = List.copyOf(recoveryCodes);
        }
    }

    public record Linked(UUID identityId, String issuer, Instant linkedAt) {}

    public record Listing(boolean password, boolean secondFactor, List<UUID> passkeys, List<Linked> identities) {
        public Listing {
            passkeys = List.copyOf(passkeys);
            identities = List.copyOf(identities);
        }
    }

    public Listing list(String handle, String host) {
        return sessionService.act(handle, host, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            return new Listing(
                    hasPassword(subject),
                    secondFactor.enrolled(subject.id()),
                    passkeys.of(subject.id()),
                    federation.linked(subject.id()).stream()
                            .map(found -> new Linked(found.id(), found.issuer(), found.linkedAt()))
                            .toList());
        });
    }

    /** A new secret that counts only after a code of it was confirmed. */
    public Enrolment enrol(String handle, String host) {
        return sessionService.act(handle, host, SessionService.Use.RESTRICTED_TOO, live -> {
            requireEnrolment(live);
            byte[] secret = codes.newSecret();
            UUID subject = live.subject().id();
            factors.savePending(subject, sealer.seal(secret, subject));
            String text = codes.text(secret);
            return new Enrolment(text, "otpauth://totp/EBENYRA?issuer=EBENYRA&secret=" + text);
        });
    }

    public Confirmed confirm(Call call, String handle, String host, String code) {
        String rotated = secrets.next();
        Optional<Confirmed> confirmed = sessionService.act(handle, host, SessionService.Use.RESTRICTED_TOO, live -> {
            requireEnrolment(live);
            Subjects.Subject subject = live.subject();
            Instant now = clock.instant();
            Optional<SecretSealer.Sealed> pending = factors.pending(subject.id());
            var step = pending.map(stored -> codes.step(sealer.open(stored, subject.id()), String.valueOf(code), now))
                    .orElse(java.util.OptionalLong.empty());
            if (step.isEmpty()) {
                return Optional.empty();
            }
            factors.confirm(subject.id(), step.getAsLong(), now);
            if (live.session().restricted()) {
                passkeys.dropAll(subject.id());
            }
            List<String> recovery = newRecoveryCodes(subject.id());
            sessions.rotateHandle(live.session().id(), Digests.sha256Hex(rotated));
            sessions.reauthenticated(live.session().id(), Assurance.L2, now);
            changed(call, live, "CredentialChanged", "totp", "factor.enrol");
            return Optional.of(new Confirmed(rotated, recovery));
        });
        return confirmed.orElseThrow(Refusals::code);
    }

    /** Players only; the factor itself is needed, and not where the book requires it. */
    public void dropFactor(Call call, String handle, String host, String code) {
        Optional<Problem> refusal = sessionService.act(handle, host, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            if (live.audience() == Audience.STAFF
                    || live.access().orElseThrow().secondFactorRequired()
                    || factors.confirmed(subject.id()).isEmpty()) {
                return Optional.of(Refusals.notAllowed());
            }
            sessionService.requireRecent(live, secondFactor.level(subject.id()));
            SecondFactor.Result result =
                    secondFactor.check(call, subject, live.session().id(), code, null, null);
            if (result != SecondFactor.Result.CODE) {
                records.refused(
                        call, live.epoch(), subject.realmId(), subject.id(), "factor.remove", "FACTOR_" + result);
                return Optional.of(result == SecondFactor.Result.LIMITED ? Refusals.tryLater() : Refusals.code());
            }
            factors.drop(subject.id());
            sessions.reauthenticated(live.session().id(), Assurance.L1, clock.instant());
            changed(call, live, "CredentialChanged", "totp", "factor.remove");
            return Optional.empty();
        });
        refusal.ifPresent(problem -> {
            throw problem;
        });
    }

    public void unlink(Call call, String handle, String host, UUID identityId) {
        sessionService.act(handle, host, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            sessionService.requireRecent(live, secondFactor.level(subject.id()));
            List<Federation.Identity> linked = federation.linked(subject.id());
            if (linked.stream().noneMatch(found -> found.id().equals(identityId))) {
                throw Problem.notFound();
            }
            requireAnother(linked.size() - 1 + (hasPassword(subject) ? 1 : 0));
            federation.unlink(identityId, subject.id());
            changed(call, live, "ExternalIdentityUnlinked", "external", "identity.unlink");
            return Boolean.TRUE;
        });
    }

    public void dropPassword(Call call, String handle, String host) {
        sessionService.act(handle, host, SessionService.Use.NORMAL, live -> {
            Subjects.Subject subject = live.subject();
            sessionService.requireRecent(live, secondFactor.level(subject.id()));
            if (!hasPassword(subject)) {
                throw Problem.notFound();
            }
            requireAnother(federation.linked(subject.id()).size());
            subjects.dropPassword(subject.id());
            subjects.voidTokens(subject.id());
            changed(call, live, "CredentialChanged", "password", "password.remove");
            return Boolean.TRUE;
        });
    }

    /** Replaces the recovery codes; they are shown once. */
    List<String> newRecoveryCodes(UUID subjectId) {
        List<String> recovery = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            recovery.add(codes.newRecoveryCode());
        }
        factors.storeCodes(subjectId, recovery.stream().map(Digests::sha256Hex).toList());
        return recovery;
    }

    private static void requireAnother(int remaining) {
        if (remaining < 1) {
            throw Problem.conflict("LAST_METHOD", "One usable sign-in method must remain");
        }
    }

    /** A password signs in only with a verified name of this subject. */
    private boolean hasPassword(Subjects.Subject subject) {
        return subjects.passwordHash(subject.id()).isPresent()
                && subjects.verified(subject.realmId(), subject.email())
                        .map(found -> found.id().equals(subject.id()))
                        .orElse(false);
    }

    /** A factor is added by someone who has none, or replaced by someone who came with a recovery code. */
    void requireEnrolment(SessionService.Live live) {
        boolean enrolled = factors.confirmed(live.subject().id()).isPresent();
        if (enrolled && !live.session().restricted()) {
            throw Problem.conflict("FACTOR_EXISTS", "Remove the second factor first");
        }
        // A session of a recovery code is at L2; it replaces whatever the subject had.
        sessionService.requireRecent(
                live,
                live.session().restricted()
                                && secondFactor.enrolled(live.subject().id())
                        ? Assurance.L2
                        : secondFactor.level(live.subject().id()));
    }

    /** Ends every other session and known browser, states the change and sends the notice. */
    void changed(Call call, SessionService.Live live, String fact, String method, String operation) {
        Subjects.Subject subject = live.subject();
        Instant now = clock.instant();
        sessions.forgetDevices(subject.id());
        subjects.voidTokens(subject.id());
        subjects.newCredentialVersion(subject.id());
        int ended = sessions.endAll(subject.id(), live.session().id(), "CREDENTIAL_CHANGED", now);
        long version = subjects.change(subject.id(), subject.state());
        records.fact(call, live.epoch(), fact, subject.id(), version, Map.of("method", method));
        records.fact(
                call,
                live.epoch(),
                "SessionsRevoked",
                subject.id(),
                version,
                Map.of("reason", "CREDENTIAL_CHANGED", "count", Integer.toString(ended)));
        records.done(call, live.epoch(), subject.realmId(), subject.id(), operation, method);
        notices.queue(subject.id(), Mailer.Kind.METHOD_CHANGED, live.session().host(), 1, now);
    }
}
