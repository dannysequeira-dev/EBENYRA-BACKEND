package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.AuthorityKeys;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Statement;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The governed bootstrap and the replacement of an administrator (ADR-032, A-REC-09). A statement signed by both offline
 * keys names environment, deployment, epoch, people, an identifier and an expiry of at most 24 hours. It is used once;
 * the bootstrap runs once for an epoch.
 */
public class Bootstrap {

    private static final Duration LONGEST = Duration.ofHours(24);
    private static final Duration INVITATION_LIFE = Duration.ofHours(72);
    private static final List<String> ADMINISTRATOR =
            List.of(new GrantSpec(Staffing.PLATFORM_ADMINISTRATOR, Grant.Scope.PLATFORM, null, null).encode());

    /** @param environment empty refuses every statement */
    public record Settings(String environment, String deployment) {}

    private final UnitOfWork transaction;
    private final EpochGate epochs;
    private final AuthorityKeys authorityKeys;
    private final Invitations invitations;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Secrets secrets;
    private final Mailer mailer;
    private final Notices notices;
    private final Records records;
    private final Clock clock;
    private final Settings settings;
    private final Staffing staffing;

    public Bootstrap(
            UnitOfWork transaction,
            EpochGate epochs,
            AuthorityKeys authorityKeys,
            Invitations invitations,
            Subjects subjects,
            Sessions sessions,
            Secrets secrets,
            Mailer mailer,
            Notices notices,
            Records records,
            Clock clock,
            Settings settings,
            Staffing staffing) {
        this.transaction = transaction;
        this.epochs = epochs;
        this.authorityKeys = authorityKeys;
        this.invitations = invitations;
        this.subjects = subjects;
        this.sessions = sessions;
        this.secrets = secrets;
        this.mailer = mailer;
        this.notices = notices;
        this.records = records;
        this.clock = clock;
        this.settings = settings;
        this.staffing = staffing;
    }

    private record Invite(String email, String token) {}

    private record Outcome(List<Invite> invites, String refusal) {}

    /** Returns the number of invitations sent. */
    public int apply(Call call, String text, String firstSignature, String secondSignature) {
        epochs.requireOpen();
        mailer.requireAvailable();
        boolean signed = authorityKeys.signed(String.valueOf(text), firstSignature, secondSignature);
        Statement statement = signed ? Statement.parse(text).orElse(null) : null;
        Outcome outcome = transaction.call(() -> {
            long epoch = epochs.admit();
            Instant now = clock.instant();
            String reason = judge(statement, epoch, now);
            if (reason == null && !invitations.useStatement(statement.id(), statement.purpose(), epoch, now)) {
                reason = "USED";
            }
            if (reason != null) {
                records.anonymous(call, epoch, null, null, "bootstrap.use", false, signed ? reason : "SIGNATURE");
                return new Outcome(List.of(), reason);
            }
            for (UUID id : statement.locks()) {
                lock(call, epoch, id, now);
            }
            List<Invite> invites = new ArrayList<>();
            for (String email : statement.emails()) {
                String token = secrets.next();
                invitations.create(
                        new Invitations.Invitation(
                                UUID.randomUUID(), null, email, ADMINISTRATOR, null, null, null, null, null),
                        Digests.sha256Hex(token),
                        epoch,
                        now,
                        now.plus(INVITATION_LIFE));
                invites.add(new Invite(email, token));
            }
            records.anonymous(
                    call, epoch, subjects.staffRealm().id(), null, "bootstrap.use", true, statement.purpose());
            return new Outcome(invites, null);
        });
        if (outcome.refusal() != null) {
            throw new Problem(ErrorKind.FORBIDDEN, "STATEMENT_REFUSED", "The statement was refused", false);
        }
        outcome.invites()
                .forEach(invite ->
                        mailer.send(new Mailer.Message(invite.email(), Mailer.Kind.INVITED, null, invite.token())));
        return outcome.invites().size();
    }

    private String judge(Statement statement, long epoch, Instant now) {
        if (statement == null) {
            return "UNREADABLE";
        }
        if (settings.environment().isBlank()
                || !settings.environment().equals(statement.environment())
                || !settings.deployment().equals(statement.deployment())) {
            return "ELSEWHERE";
        }
        if (statement.epoch() != epoch) {
            return "EPOCH";
        }
        if (!statement.expires().isAfter(now) || statement.expires().isAfter(now.plus(LONGEST))) {
            return "EXPIRY";
        }
        boolean bootstrap = "BOOTSTRAP".equals(statement.purpose())
                && statement.emails().size() == 2
                && !statement.emails().get(0).equals(statement.emails().get(1))
                && statement.locks().isEmpty();
        if (bootstrap) {
            return null;
        }
        if (!"REPLACEMENT".equals(statement.purpose()) || statement.emails().size() != 1) {
            return "FORM";
        }
        List<UUID> usable = staffing.administrators(null);
        if (usable.size() >= 2) {
            return "ADMINISTRATORS_EXIST";
        }
        // Only platform administrators may be named; anybody else is out of reach of the keys.
        return usable.containsAll(statement.locks()) ? null : "LOCK_UNKNOWN";
    }

    private void lock(Call call, long epoch, UUID id, Instant now) {
        Subjects.Subject subject = subjects.lock(id).orElseThrow();
        sessions.endAll(id, null, "CONTAINED", now);
        sessions.forgetDevices(id);
        subjects.voidTokens(id);
        long version = subjects.change(id, SubjectState.LOCKED);
        records.factBy("AUTHORITY", "offline-keys", call, epoch, "SubjectLocked", id, version, Map.of());
        records.anonymous(call, epoch, subject.realmId(), id, "subject.contain", true, "REPLACEMENT");
        notices.queue(id, Mailer.Kind.ACCOUNT_RESTRICTED, null, 0, now);
    }

    /** For the alert: every use in the last day. */
    public int recentUses() {
        return transaction.readOnly(
                () -> invitations.statementsUsedSince(clock.instant().minus(LONGEST)));
    }
}
