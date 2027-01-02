package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Blocklist;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.OneTimeCodes;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.PasswordHasher;
import com.ebenyra.identity.application.port.SecretSealer;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Audience;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.LoginName;
import com.ebenyra.identity.domain.PasswordRules;
import com.ebenyra.identity.domain.SubjectState;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * The acceptance of invitations of staff (D012-14, A-STF-11). An invitation works once, for its address, and gives
 * nothing before a second factor. Inviter and approver are judged again at the acceptance, which gives the grants. The
 * invitation itself is a change of {@link Administration}.
 */
public class StaffInvitations {

    private static final Duration LIFE = Duration.ofHours(72);

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final SessionService sessionService;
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
    private final PasswordHasher hasher;
    private final Blocklist blocklist;
    private final Records records;
    private final Clock clock;
    private final Redemptions redemptions;
    private final Notices notices;
    private final Actors actors;
    private final Staffing staffing;
    private final Governance governance;

    public StaffInvitations(
            UnitOfWork transaction,
            EpochGate epochs,
            SessionService sessionService,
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
            PasswordHasher hasher,
            Blocklist blocklist,
            Records records,
            Clock clock,
            Redemptions redemptions,
            Notices notices,
            Actors actors,
            Staffing staffing,
            Governance governance) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.sessionService = sessionService;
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
        this.hasher = hasher;
        this.blocklist = blocklist;
        this.records = records;
        this.clock = clock;
        this.redemptions = redemptions;
        this.notices = notices;
        this.actors = actors;
        this.staffing = staffing;
        this.governance = governance;
    }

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

    /** A new factor secret for the invited person, shown before anything exists. */
    public Prepared prepare(Call call, String token, String handoverCode) {
        epochs.requireOpen();
        call.network();
        byte[] secret = codes.newSecret();
        Outcome<Prepared> outcome = transaction.call(() -> {
            Optional<Invitations.Invitation> found = waiting(token, epochs.admit());
            if (found.isEmpty() || !handedOver(found.get(), handoverCode)) {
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
    public Accepted accept(Call call, String token, String password, String code, String handoverCode) {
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
            if (found.isEmpty() || !handedOver(found.get(), handoverCode)) {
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
        Outcome<Accepted> outcome = refusable(() -> transaction.call(() -> apply(call, token, hash, code)));
        return outcome.get();
    }

    private Outcome<Accepted> apply(Call call, String token, String hash, String code) {
        long epoch = epochs.admit();
        if (redemptions.exhausted(call)) {
            return new Outcome<>(null, Refusals.tryLater());
        }
        Instant now = clock.instant();
        // The tenant head before the invitation and the subject, as every command of authority takes them.
        Optional<Invitations.Invitation> seen = invitations.peek(Digests.sha256Hex(token), epoch, now);
        // An enrolment after a reset touches the grants of every tenant of the subject.
        seen.ifPresent(invitation -> {
            List<UUID> heads = new ArrayList<>();
            heads.add(invitation.tenantId());
            // A bootstrap of a person who is staff already replaces the methods as a reset does.
            if (invitation.resetSubject() != null) {
                heads.addAll(governance.tenantsOf(invitation.resetSubject()));
            } else if (invitation.bootstrap()) {
                subjects.verified(subjects.staffRealm().id(), invitation.email())
                        .ifPresent(known -> heads.addAll(governance.tenantsOf(known.id())));
            }
            Actors.ordered(heads).forEach(governance::lockTenant);
        });
        Optional<Invitations.Invitation> found = waiting(token, epoch);
        if (found.isEmpty()) {
            return new Outcome<>(null, Refusals.token());
        }
        Invitations.Invitation invitation = found.get();
        boolean reset = invitation.resetSubject() != null;
        Subjects.Realm realm = subjects.staffRealm();
        if (!invitation.bootstrap()
                && !reset
                && !authority.mayInvite(
                        invitation.inviter(), invitation.approver(), invitation.tenantId(), invitation.grants())) {
            invitations.voided(invitation.id(), now);
            records.anonymous(call, epoch, realm.id(), null, "invitation.accept", false, "NO_AUTHORITY");
            return new Outcome<>(null, Refusals.token());
        }
        Optional<Subjects.Subject> existing = (reset
                        ? Optional.of(invitation.resetSubject())
                        : subjects.verified(realm.id(), invitation.email()).map(Subjects.Subject::id))
                .flatMap(subjects::lock);
        if (existing.isPresent() && !invitation.bootstrap() && !reset) {
            return new Outcome<>(null, Problem.conflict("SIGN_IN_TO_ACCEPT", "Sign in to accept this invitation"));
        }
        if (existing.isPresent()
                && existing.get().state() != SubjectState.ACTIVE
                && existing.get().state() != SubjectState.RECOVERY_HOLD
                && !reset) {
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
        if (own(invitation, id)) {
            invitations.voided(invitation.id(), now);
            records.anonymous(call, epoch, realm.id(), id, "invitation.accept", false, "OWN_AUTHORITY");
            return new Outcome<>(null, Refusals.token());
        }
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
        invitations.voidResets(id, now);
        if (existing.isPresent()) {
            // The methods are new: every grant waits for its tenant, and whatever was confirmed meanwhile waits again.
            governance.unconfirm(id);
            governance.tenantsOf(id).forEach(governance::raiseVersion);
            governance.raiseVersion(null);
        }
        if (!reset) {
            give(invitation, id, epoch, now);
        }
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
        String digest = Digests.sha256Hex(String.valueOf(token));
        Optional<Problem> refusal = refusable(() -> actors.command(
                call,
                handle,
                "invitation.accept",
                actor -> new Actors.Touch(
                        invitations
                                .peek(digest, epochs.admit(), clock.instant())
                                .map(invitation -> java.util.Collections.singletonList(invitation.tenantId()))
                                .orElse(List.of()),
                        List.of()),
                actor -> {
                    Instant now = clock.instant();
                    sessionService.requireRecent(actor.session(), Audience.STAFF, actor.enrolled());
                    Optional<Invitations.Invitation> found = waiting(token, actor.epoch())
                            .filter(invitation -> !invitation.bootstrap()
                                    && invitation.resetSubject() == null
                                    && invitation.email().equals(actor.subject().email()));
                    if (found.isEmpty()) {
                        return Optional.of(Refusals.token());
                    }
                    Invitations.Invitation invitation = found.get();
                    if (own(invitation, actor.id())
                            || !authority.mayInvite(
                                    invitation.inviter(),
                                    invitation.approver(),
                                    invitation.tenantId(),
                                    invitation.grants())) {
                        invitations.voided(invitation.id(), now);
                        records.refused(
                                call,
                                actor.epoch(),
                                actor.subject().realmId(),
                                actor.id(),
                                "invitation.accept",
                                "NO_AUTHORITY");
                        return Optional.of(Refusals.token());
                    }
                    invitations.accepted(invitation.id(), actor.id(), now);
                    give(invitation, actor.id(), actor.epoch(), now);
                    records.done(
                            call,
                            actor.epoch(),
                            actor.subject().realmId(),
                            actor.id(),
                            "invitation.accept",
                            "EXISTING");
                    return Optional.<Problem>empty();
                }));
        refusal.ifPresent(problem -> {
            throw problem;
        });
    }

    /** An enrolment after a reset also takes the code of the approver; both are judged again when it is applied. */
    private static boolean handedOver(Invitations.Invitation invitation, String code) {
        if (invitation.resetSubject() == null) {
            return true;
        }
        return invitation.handoverDigest() != null
                && code != null
                && MessageDigest.isEqual(
                        HexFormat.of().parseHex(invitation.handoverDigest()),
                        HexFormat.of().parseHex(Digests.sha256Hex(code)));
    }

    /** Whether the person asked for or approved the invitation that they accept. */
    private static boolean own(Invitations.Invitation invitation, UUID subjectId) {
        return subjectId.equals(invitation.inviter()) || subjectId.equals(invitation.approver());
    }

    /**
     * Gives the pending grants, under the lock of the tenant. The rules of administrators are judged here too: a second
     * one is completed only with a registered recovery key, and a marked tenant takes no administrative grant from an
     * invitation while it has fewer than two.
     */
    private void give(Invitations.Invitation invitation, UUID subjectId, long epoch, Instant now) {
        UUID tenant = invitation.tenantId();
        int before = staffing.administrators(tenant).size();
        boolean marked = tenant != null && staffing.marked(tenant);
        boolean administrative = false;
        for (String text : invitation.grants()) {
            GrantSpec spec = GrantSpec.decode(text);
            Governance.Role role = staffing.grantable(tenant, spec);
            administrative |= Staffing.administrative(role, spec.scope());
            governance.giveGrant(
                    subjectId, tenant, spec, role.version(), epoch, invitation.inviter(), invitation.approver(), now);
        }
        staffing.requireCompatible(subjectId, tenant);
        if (marked && administrative && before < 2) {
            throw Denied.forbidden("TENANT_STATEMENT_REQUIRED");
        }
        if (tenant != null && staffing.administrators(tenant).size() >= 2) {
            if (before < 2 && governance.recoveryKey(tenant).isEmpty()) {
                throw Denied.conflict("RECOVERY_KEY_REQUIRED");
            }
            governance.mark(tenant, now);
        }
        governance.raiseVersion(tenant);
    }

    private static <T> T refusable(java.util.function.Supplier<T> work) {
        try {
            return work.get();
        } catch (Denied denied) {
            throw denied.problem();
        }
    }

    private Optional<Invitations.Invitation> waiting(String token, long epoch) {
        return invitations.waiting(Digests.sha256Hex(String.valueOf(token)), epoch, clock.instant());
    }
}
