package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Factors;
import com.ebenyra.identity.application.port.Federation;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.PasskeyStore;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Sessions;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the platform does to a staff subject in all tenants. Lock and disable need one person, undoing them and a factor
 * reset need two. A lock and a factor reset are never refused for the administrators that remain.
 */
class StaffKinds {

    private static final Logger LOG = LoggerFactory.getLogger(StaffKinds.class);
    private static final Duration ENROLMENT_LIFE = Duration.ofHours(72);
    private static final int CONTAINED_PER_HOUR = 3;
    private static final Delegation.Reach PLATFORM = Delegation.Reach.platform();

    private final Staffing staffing;
    private final Governance governance;
    private final Subjects subjects;
    private final Sessions sessions;
    private final Factors factors;
    private final PasskeyStore passkeys;
    private final Federation federation;
    private final Invitations invitations;
    private final Secrets secrets;
    private final Notices notices;
    private final Records records;
    private final Statements statements;
    private final Clock clock;

    StaffKinds(
            Staffing staffing,
            Governance governance,
            Subjects subjects,
            Sessions sessions,
            Factors factors,
            PasskeyStore passkeys,
            Federation federation,
            Invitations invitations,
            Secrets secrets,
            Notices notices,
            Records records,
            Statements statements,
            Clock clock) {
        this.staffing = staffing;
        this.governance = governance;
        this.subjects = subjects;
        this.sessions = sessions;
        this.factors = factors;
        this.passkeys = passkeys;
        this.federation = federation;
        this.invitations = invitations;
        this.secrets = secrets;
        this.notices = notices;
        this.records = records;
        this.statements = statements;
        this.clock = clock;
    }

    List<ChangeKind> all() {
        return List.of(
                new Kind("LOCK", "identity:staff-subject.lock", Permission.Risk.NORMAL, false),
                new Kind("DISABLE", "identity:staff-subject.disable", Permission.Risk.SENSITIVE, false),
                new Kind("UNLOCK", "identity:staff-subject.unlock", Permission.Risk.CRITICAL, true),
                new Kind("ENABLE", "identity:staff-subject.enable", Permission.Risk.CRITICAL, true),
                new Kind("FACTOR_RESET", "identity:staff-subject.factor.reset", Permission.Risk.CRITICAL, true));
    }

    private final class Kind implements ChangeKind {

        private final String name;
        private final String permission;
        private final Permission.Risk risk;
        private final boolean two;

        private Kind(String name, String permission, Permission.Risk risk, boolean two) {
            this.name = name;
            this.permission = permission;
            this.risk = risk;
            this.two = two;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public Permission.Risk risk() {
            return risk;
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of(UUID.fromString(data.get("subject")));
        }

        /** The platform and every tenant where the person has authority. */
        @Override
        public Collection<UUID> tenants(UUID tenantId, Map<String, String> data) {
            List<UUID> all = new ArrayList<>(governance.tenantsOf(UUID.fromString(data.get("subject"))));
            all.add(null);
            return all;
        }

        private Subjects.Subject target(Request request) {
            return subjects.find(request.id("subject"))
                    .filter(subject ->
                            subject.realmId().equals(subjects.staffRealm().id()))
                    .orElseThrow(() -> Denied.unseen("SUBJECT_UNKNOWN"));
        }

        private boolean allowed(SubjectState state) {
            return switch (name) {
                case "LOCK" -> state == SubjectState.ACTIVE;
                case "DISABLE" -> state == SubjectState.ACTIVE || state == SubjectState.LOCKED;
                case "UNLOCK" -> state == SubjectState.LOCKED;
                case "ENABLE" -> state == SubjectState.DISABLED;
                default -> state == SubjectState.ACTIVE || state == SubjectState.RECOVERY_HOLD;
            };
        }

        @Override
        public boolean judge(Request request) {
            Subjects.Subject target = target(request);
            if (request.requester().equals(target.id())) {
                throw Denied.forbidden("OWN_AUTHORITY");
            }
            if (!staffing.may(request.requester(), permission, PLATFORM)) {
                throw Denied.forbidden("NO_AUTHORITY");
            }
            if (!allowed(target.state())) {
                throw Denied.conflict("STATE_CONFLICT");
            }
            if (!two) {
                Set<UUID> contained = governance.containedBy(
                        request.requester(), name, clock.instant().minus(Duration.ofHours(1)));
                contained.add(target.id());
                if (contained.size() > CONTAINED_PER_HOUR) {
                    LOG.warn("A person contained more than {} staff subjects within an hour", CONTAINED_PER_HOUR);
                    throw Denied.forbidden("CONTAINMENT_LIMIT");
                }
            }
            return two;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            if (approver.equals(request.requester())
                    || approver.equals(request.id("subject"))
                    || !staffing.may(approver, "identity:change.approve", PLATFORM)) {
                throw Denied.forbidden("NOT_AN_APPROVER");
            }
        }

        @Override
        public boolean protective(Request request) {
            return "LOCK".equals(name) || "FACTOR_RESET".equals(name) || "UNLOCK".equals(name);
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            return two && staffing.holdsAdministrativeGrant(request.id("subject"), tenantId);
        }

        @Override
        public boolean stated(Request request, UUID tenantId) {
            return statements.stands(request, tenantId, request.id("subject"));
        }

        @Override
        public Result apply(Request request) {
            Subjects.Subject target = target(request);
            UUID id = target.id();
            Instant now = clock.instant();
            for (UUID tenant : governance.tenantsOf(id)) {
                statements.spend(request, tenant, id);
                governance.raiseVersion(tenant);
            }
            governance.raiseVersion(null);
            // A code of an earlier reset works no longer, whatever is done to the subject.
            invitations.voidResets(id, now);
            sessions.endAll(id, null, "CONTAINED", now);
            sessions.forgetDevices(id);
            subjects.voidTokens(id);
            return switch (name) {
                case "LOCK" -> contained(request, id, SubjectState.LOCKED, "SubjectLocked");
                case "DISABLE" -> contained(request, id, SubjectState.DISABLED, "SubjectDisabled");
                case "ENABLE" -> enabled(request, id);
                default -> replaced(request, target);
            };
        }

        private Result changed(Request request, UUID id, SubjectState state, String type) {
            long version = subjects.change(id, state);
            records.authority(
                    request.call(), request.epoch(), request.requester(), type, "Subject", id, version, null, Map.of());
            notices.queue(id, Mailer.Kind.ACCOUNT_RESTRICTED, null, 0, clock.instant());
            return Result.done("subjectId", id, "state", state.name());
        }

        /** The grants come back as after a replacement of methods: each waits for its tenant. */
        private Result enabled(Request request, UUID id) {
            governance.unconfirm(id);
            return changed(request, id, SubjectState.ACTIVE, "SubjectEnabled");
        }

        private Result contained(Request request, UUID id, SubjectState state, String type) {
            governance.contained(request.requester(), id, name, clock.instant());
            if (!governance.grantsOfSubject(id).isEmpty()) {
                LOG.warn("A person of staff with authority was contained: {}", state);
            }
            return changed(request, id, state, type);
        }

        /**
         * Every method is replaced and every grant waits for its tenant. The subject stays locked until the enrolment,
         * which takes two single-use values: a token mailed to the verified address of the subject, which neither person
         * of the reset sees, and a code answered to the approver, to hand over outside that mailbox.
         */
        private Result replaced(Request request, Subjects.Subject target) {
            UUID id = target.id();
            Instant now = clock.instant();
            federation.linked(id).forEach(identity -> federation.unlink(identity.id(), id));
            passkeys.dropAll(id);
            factors.drop(id);
            subjects.dropPassword(id);
            subjects.newCredentialVersion(id);
            governance.unconfirm(id);
            long version = subjects.change(id, SubjectState.LOCKED);
            records.authority(
                    request.call(),
                    request.epoch(),
                    request.requester(),
                    "UNLOCK".equals(name) ? "SubjectUnlocked" : "CredentialChanged",
                    "Subject",
                    id,
                    version,
                    null,
                    Map.of("reason", name));
            String token = secrets.next();
            // Mailed token and handover code: the mailbox alone and the approver alone can enrol nothing.
            String handover = secrets.next();
            invitations.create(
                    new Invitations.Invitation(
                            UUID.randomUUID(),
                            null,
                            target.email(),
                            List.of("-"),
                            request.requester(),
                            request.approver(),
                            id,
                            Digests.sha256Hex(handover),
                            null),
                    Digests.sha256Hex(token),
                    request.epoch(),
                    now,
                    now.plus(ENROLMENT_LIFE));
            notices.queue(id, Mailer.Kind.METHOD_CHANGED, null, 0, now);
            return new Result(
                    new java.util.LinkedHashMap<>(
                            Map.of("subjectId", id, "state", SubjectState.LOCKED.name(), "handoverCode", handover)),
                    List.of(new Mailer.Message(target.email(), Mailer.Kind.INVITED, null, token)));
        }
    }
}
