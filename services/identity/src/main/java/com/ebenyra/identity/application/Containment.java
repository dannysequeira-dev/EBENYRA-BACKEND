package com.ebenyra.identity.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.AttemptKeys;
import com.ebenyra.identity.application.port.Attempts;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.SubjectState;
import com.ebenyra.identity.domain.Throttle;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The protective actions that C2 can offer: lock and disable. Neither can be undone here; unlock and enable need two
 * people and come with the grants of C3. */
public class Containment {

    private static final Duration HOUR = Duration.ofHours(1);
    private static final String LIMIT_REASON = "CONTAINMENT_LIMIT";

    private final UnitOfWork transaction;
    private final Attempts attempts;
    private final AttemptKeys keys;
    private final EpochGate epochs;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Notices notices;
    private final Records records;
    private final Clock clock;
    private final Governance governance;
    private final Staffing staffing;
    private final Invitations invitations;

    public Containment(
            UnitOfWork transaction,
            EpochGate epochs,
            Subjects subjects,
            Sessions sessions,
            Notices notices,
            Records records,
            Attempts attempts,
            AttemptKeys keys,
            Clock clock,
            Governance governance,
            Staffing staffing,
            Invitations invitations) {
        this.transaction = transaction;
        this.attempts = attempts;
        this.keys = keys;
        this.epochs = epochs;
        this.subjects = subjects;
        this.sessions = sessions;
        this.notices = notices;
        this.records = records;
        this.clock = clock;
        this.governance = governance;
        this.staffing = staffing;
        this.invitations = invitations;
    }

    /** Locks and disablings, and uses of recovery statements, of the last hour. No person is named. */
    public long containedRecently() {
        return transaction.readOnly(
                () -> governance.containmentsSince(clock.instant().minus(HOUR)));
    }

    public long recoveryStatementsRecently() {
        return transaction.readOnly(
                () -> governance.tenantStatementsSince(clock.instant().minus(HOUR)));
    }

    /** Containments beyond the limit of one hour, for the alert. */
    public long refusedRecently() {
        return transaction.readOnly(
                () -> attempts.refusals(LIMIT_REASON, clock.instant().minus(HOUR)));
    }

    private List<UUID> headsOf(UUID subjectId) {
        List<UUID> heads = new ArrayList<>(governance.tenantsOf(subjectId));
        heads.add(null);
        return heads;
    }

    /** @param action LOCK or DISABLE */
    public void contain(Call call, UUID subjectId, String action) {
        boolean lock = "LOCK".equals(action);
        if (!lock && !"DISABLE".equals(action)) {
            throw Problem.invalid("ACTION_UNKNOWN", "Unknown action");
        }
        epochs.requireOpen();
        boolean taken = transaction.call(() -> {
            epochs.admit();
            Instant now = clock.instant();
            String actor = keys.of("contain|" + action + "|" + call.presenter());
            attempts.lock(actor);
            if (attempts.requestsOfName("CONTAINMENT", actor, now.minus(HOUR)) >= Throttle.CONTAINMENTS_PER_HOUR) {
                attempts.countRefusal(LIMIT_REASON, now);
                return false;
            }
            attempts.reserve(
                    new Attempts.Reservation(UUID.randomUUID(), "CONTAINMENT", actor, actor, actor, null, now));
            return true;
        });
        if (!taken) {
            throw Refusals.tryLater();
        }
        transaction.run(() -> {
            long epoch = epochs.admit();
            // Tenant heads before the subject, in the order that every command takes them.
            Set<UUID> judged = lock ? Set.of() : Actors.ordered(headsOf(subjectId));
            judged.forEach(governance::lockTenant);
            Subjects.Subject subject = subjects.lock(subjectId).orElseThrow(Problem::notFound);
            boolean allowed =
                    subject.state() == SubjectState.ACTIVE || (!lock && subject.state() == SubjectState.LOCKED);
            if (!allowed) {
                throw Problem.conflict("STATE_CONFLICT", "The subject cannot take this action in its state");
            }
            // One workload is one person: it never leaves a tenant or the platform with fewer than two administrators.
            if (!lock) {
                for (UUID tenant : judged) {
                    List<UUID> administrators = staffing.administrators(tenant);
                    if (administrators.contains(subjectId) && administrators.size() <= 2) {
                        throw Problem.conflict("LAST_ADMINISTRATOR", "An administrator would not remain");
                    }
                }
            }
            Instant now = clock.instant();
            invitations.voidResets(subjectId, now);
            sessions.endAll(subjectId, null, "CONTAINED", now);
            sessions.forgetDevices(subjectId);
            subjects.voidTokens(subjectId);
            long version = subjects.change(subjectId, lock ? SubjectState.LOCKED : SubjectState.DISABLED);
            records.factBy(
                    "WORKLOAD",
                    call.presenter(),
                    call,
                    epoch,
                    lock ? "SubjectLocked" : "SubjectDisabled",
                    subjectId,
                    version,
                    Map.of());
            records.workload(call, epoch, subject.realmId(), subjectId, "subject.contain", true, action);
            notices.queue(subjectId, Mailer.Kind.ACCOUNT_RESTRICTED, null, 0, now);
        });
    }
}
