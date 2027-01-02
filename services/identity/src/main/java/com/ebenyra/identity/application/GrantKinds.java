package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Invitations;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.Secrets;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.Restriction;
import com.ebenyra.identity.domain.Target;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Grants, invitations, restrictions and roles of staff. */
class GrantKinds {

    private static final Logger LOG = LoggerFactory.getLogger(GrantKinds.class);
    private static final Duration INVITATION_LIFE = Duration.ofHours(72);
    private static final int RESTRICTED_PER_HOUR = 3;

    private final Staffing staffing;
    private final Approvers approvers;
    private final Governance governance;
    private final Subjects subjects;
    private final Invitations invitations;
    private final Secrets secrets;
    private final Notices notices;
    private final Records records;
    private final Statements statements;
    private final Clock clock;

    GrantKinds(
            Staffing staffing,
            Approvers approvers,
            Governance governance,
            Subjects subjects,
            Invitations invitations,
            Secrets secrets,
            Notices notices,
            Records records,
            Statements statements,
            Clock clock) {
        this.staffing = staffing;
        this.approvers = approvers;
        this.governance = governance;
        this.subjects = subjects;
        this.invitations = invitations;
        this.secrets = secrets;
        this.notices = notices;
        this.records = records;
        this.statements = statements;
        this.clock = clock;
    }

    List<ChangeKind> all() {
        return List.of(
                new Give(),
                new Invite(),
                new Revoke(),
                new Confirm(),
                new Restrict(),
                new Lift(),
                new WriteRole(),
                new WithdrawRole());
    }

    /** A fact about a member of staff, in the chain; the subject takes a new version. */
    void subjectFact(ChangeKind.Request request, String type, UUID subjectId, Map<String, String> data) {
        Subjects.Subject subject = subjects.find(subjectId).orElseThrow();
        long version = subjects.change(subjectId, subject.state());
        records.authority(
                request.call(),
                request.epoch(),
                request.requester(),
                type,
                "Subject",
                subjectId,
                version,
                request.tenantId(),
                data);
    }

    private Subjects.Subject member(UUID subjectId) {
        return subjects.find(subjectId)
                .filter(subject ->
                        subject.realmId().equals(subjects.staffRealm().id()))
                .orElseThrow(() -> Denied.unseen("SUBJECT_UNKNOWN"));
    }

    private static void notSelf(ChangeKind.Request request, UUID subjectId) {
        if (request.requester().equals(subjectId)) {
            throw Denied.forbidden("OWN_AUTHORITY");
        }
    }

    private Delegation.Reach reachOf(Grant grant) {
        return grant.bookId() == null ? Delegation.Reach.of(grant) : staffing.reach(grant.tenantId(), grant.bookId());
    }

    /** For taking away: a directory that cannot be read does not stop it. */
    private Delegation.Reach storedReachOf(Grant grant) {
        return grant.bookId() == null
                ? Delegation.Reach.of(grant)
                : staffing.storedReach(grant.tenantId(), grant.bookId());
    }

    private void requireRight(ChangeKind.Request request, String permission, Delegation.Reach reach) {
        if (!staffing.may(request.requester(), permission, reach)) {
            throw Denied.forbidden("NO_AUTHORITY");
        }
    }

    private Governance.Held held(ChangeKind.Request request) {
        return governance
                .grant(request.id("grant"))
                .filter(found -> Objects.equals(found.tenantId(), request.tenantId()))
                .orElseThrow(() -> Denied.unseen("GRANT_UNKNOWN"));
    }

    private void giveGrant(ChangeKind.Request request, UUID subjectId, GrantSpec spec) {
        Governance.Role role = staffing.grantable(request.tenantId(), spec);
        governance.giveGrant(
                subjectId,
                request.tenantId(),
                spec,
                role.version(),
                request.epoch(),
                request.requester(),
                request.approver(),
                clock.instant());
        staffing.requireCompatible(subjectId, request.tenantId());
        governance.raiseVersion(request.tenantId());
        subjectFact(
                request,
                "GrantGiven",
                subjectId,
                Map.of("role", role.id().toString(), "scope", spec.scope().name()));
    }

    private final class Give implements ChangeKind {
        @Override
        public String name() {
            return "GRANT";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of(UUID.fromString(data.get("subject")));
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.SENSITIVE;
        }

        @Override
        public boolean judge(Request request) {
            GrantSpec spec = GrantSpec.decode(request.text("grant"));
            UUID subject = request.id("subject");
            member(subject);
            notSelf(request, subject);
            staffing.requireGiver(request.requester(), request.tenantId(), spec, "identity:grant.write");
            return staffing.critical(staffing.grantable(request.tenantId(), spec), spec.scope());
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            GrantSpec spec = GrantSpec.decode(request.text("grant"));
            approvers.require(
                    request, approver, staffing.reach(request.tenantId(), spec), request.id("subject"), null, true);
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            GrantSpec spec = GrantSpec.decode(request.text("grant"));
            return Staffing.administrative(staffing.grantable(tenantId, spec), spec.scope());
        }

        @Override
        public Result apply(Request request) {
            giveGrant(request, request.id("subject"), GrantSpec.decode(request.text("grant")));
            return Result.done();
        }
    }

    private final class Invite implements ChangeKind {
        private List<GrantSpec> specs(Map<String, String> data) {
            return Arrays.stream(data.get("grants").split(" "))
                    .map(GrantSpec::decode)
                    .toList();
        }

        @Override
        public String name() {
            return "INVITE";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of();
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.SENSITIVE;
        }

        /** Nobody invites their own address, nor approves an invitation to it. */
        private void requireNotOwn(Request request, UUID person) {
            if (subjects.find(person).orElseThrow().email().equals(request.text("email"))) {
                throw Denied.forbidden("OWN_AUTHORITY");
            }
        }

        @Override
        public boolean judge(Request request) {
            requireNotOwn(request, request.requester());
            boolean two = false;
            for (GrantSpec spec : specs(request.data())) {
                staffing.requireGiver(request.requester(), request.tenantId(), spec, "identity:staff.invite");
                two |= staffing.critical(staffing.grantable(request.tenantId(), spec), spec.scope());
            }
            return two;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            requireNotOwn(request, approver);
            for (GrantSpec spec : specs(request.data())) {
                approvers.require(request, approver, staffing.reach(request.tenantId(), spec), null, null, true);
            }
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            return specs(request.data()).stream()
                    .anyMatch(spec -> Staffing.administrative(staffing.grantable(tenantId, spec), spec.scope()));
        }

        /** The grants stay in the invitation and are given at the acceptance, when both are judged again. */
        @Override
        public Result apply(Request request) {
            String token = secrets.next();
            UUID id = UUID.randomUUID();
            Instant now = clock.instant();
            invitations.create(
                    new Invitations.Invitation(
                            id,
                            request.tenantId(),
                            request.text("email"),
                            specs(request.data()).stream()
                                    .map(GrantSpec::encode)
                                    .toList(),
                            request.requester(),
                            request.approver(),
                            null,
                            null,
                            null),
                    Digests.sha256Hex(token),
                    request.epoch(),
                    now,
                    now.plus(INVITATION_LIFE));
            records.authority(
                    request.call(),
                    request.epoch(),
                    request.requester(),
                    "StaffInvited",
                    "Invitation",
                    id,
                    1,
                    request.tenantId(),
                    Map.of());
            return new Result(
                    new java.util.LinkedHashMap<>(Map.of("invitationId", id)),
                    List.of(new Mailer.Message(request.text("email"), Mailer.Kind.INVITED, null, token)));
        }
    }

    private final class Revoke implements ChangeKind {
        @Override
        public String name() {
            return "REVOKE";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return governance
                    .grant(UUID.fromString(data.get("grant")))
                    .map(held -> List.of(held.subjectId()))
                    .orElse(List.of());
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.NORMAL;
        }

        @Override
        public boolean judge(Request request) {
            Governance.Held held = held(request);
            notSelf(request, held.subjectId());
            requireRight(request, "identity:grant.revoke", storedReachOf(held.grant()));
            return false;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            Governance.Held held = held(request);
            approvers.require(request, approver, storedReachOf(held.grant()), null, held.subjectId(), true);
        }

        @Override
        public Result apply(Request request) {
            Governance.Held held = held(request);
            governance.revoke(held.id(), clock.instant());
            governance.raiseVersion(request.tenantId());
            subjectFact(
                    request,
                    "GrantRevoked",
                    held.subjectId(),
                    Map.of("grant", held.id().toString()));
            Set<UUID> books = new TreeSet<>();
            if (held.grant().bookId() != null) {
                books.add(held.grant().bookId());
            }
            return Result.done("scope", held.grant().scope().name(), "books", books);
        }
    }

    /** After a factor reset a grant is confirmed, after a declared restore it is attested; both the same way. */
    private final class Confirm implements ChangeKind {
        @Override
        public String name() {
            return "CONFIRM";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return governance
                    .grant(UUID.fromString(data.get("grant")))
                    .map(held -> List.of(held.subjectId()))
                    .orElse(List.of());
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.SENSITIVE;
        }

        /** Nobody who replaced the methods of a person, or brought them back, confirms anything of that person. */
        private Set<UUID> resetters(UUID subjectId) {
            Set<UUID> people = new HashSet<>();
            for (String kind : List.of("FACTOR_RESET", "UNLOCK", "ENABLE")) {
                people.addAll(governance.peopleOfApplied(kind, subjectId));
            }
            return people;
        }

        private void notTheResetter(UUID person, UUID subjectId) {
            if (resetters(subjectId).contains(person)) {
                throw Denied.forbidden("DID_THE_RESET");
            }
        }

        private String permission(Request request, Governance.Held held) {
            return held.grant().attestedEpoch() < request.epoch()
                    ? "identity:recovery.attest"
                    : "identity:grant.confirm";
        }

        @Override
        public boolean judge(Request request) {
            Governance.Held held = held(request);
            notSelf(request, held.subjectId());
            if (held.grant().confirmed() && held.grant().attestedEpoch() >= request.epoch()) {
                throw Denied.conflict("GRANT_CONFIRMED");
            }
            notTheResetter(request.requester(), held.subjectId());
            requireRight(request, permission(request, held), reachOf(held.grant()));
            Governance.Role role = governance.roleOfGrant(held.id()).orElseThrow();
            return staffing.critical(role, held.grant().scope());
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            Governance.Held held = held(request);
            notTheResetter(approver, held.subjectId());
            approvers.require(
                    request,
                    approver,
                    reachOf(held.grant()),
                    held.subjectId(),
                    null,
                    true,
                    resetters(held.subjectId()));
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            Governance.Held held = held(request);
            return Staffing.administrative(
                    governance.roleOfGrant(held.id()).orElseThrow(),
                    held.grant().scope());
        }

        @Override
        public boolean stated(Request request, UUID tenantId) {
            return statements.stands(request, tenantId, held(request).subjectId());
        }

        @Override
        public Result apply(Request request) {
            Governance.Held held = held(request);
            statements.spend(request, request.tenantId(), held.subjectId());
            governance.confirm(held.id(), request.epoch());
            governance.raiseVersion(request.tenantId());
            subjectFact(
                    request,
                    "GrantConfirmed",
                    held.subjectId(),
                    Map.of("grant", held.id().toString()));
            return Result.done();
        }
    }

    private final class Restrict implements ChangeKind {
        @Override
        public String name() {
            return "RESTRICT";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of(UUID.fromString(data.get("subject")));
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.NORMAL;
        }

        private Restriction.Kind kind(Request request) {
            return Arrays.stream(Restriction.Kind.values())
                    .filter(kind -> kind.name().equals(request.text("kind")))
                    .findFirst()
                    .orElseThrow(() -> Denied.invalid("KIND_INVALID"));
        }

        private Delegation.Reach reach(Request request) {
            boolean ofBook = kind(request) == Restriction.Kind.BOOK;
            if (request.tenantId() == null || ofBook != (request.id("book") != null)) {
                throw Denied.invalid("SCOPE_INVALID");
            }
            return staffing.storedReach(request.tenantId(), request.id("book"));
        }

        private String permission(Request request) {
            return kind(request) == Restriction.Kind.DESK ? "identity:restriction.desk" : "identity:restriction.write";
        }

        @Override
        public boolean judge(Request request) {
            UUID subject = request.id("subject");
            member(subject);
            notSelf(request, subject);
            requireRight(request, permission(request), reach(request));
            if (governance.grantsOfSubject(subject).stream()
                    .noneMatch(held -> request.tenantId().equals(held.tenantId()))) {
                throw Denied.unseen("SUBJECT_NOT_HERE");
            }
            Set<UUID> persons = new HashSet<>(
                    governance.restrictedBy(request.requester(), clock.instant().minus(Duration.ofHours(1))));
            persons.add(subject);
            if (persons.size() > RESTRICTED_PER_HOUR) {
                LOG.warn("A person restricted more than {} persons within an hour", RESTRICTED_PER_HOUR);
                throw Denied.forbidden("RESTRICTION_LIMIT");
            }
            return false;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            approvers.require(request, approver, reach(request), null, request.id("subject"), true);
        }

        @Override
        public Result apply(Request request) {
            UUID subject = request.id("subject");
            UUID id = UUID.randomUUID();
            governance.restrict(
                    new Governance.Restricted(
                            id, subject, request.tenantId(), kind(request), request.id("book"), false),
                    request.requester(),
                    clock.instant());
            governance.raiseVersion(request.tenantId());
            subjectFact(
                    request,
                    "StaffRestricted",
                    subject,
                    Map.of("restriction", id.toString(), "kind", request.text("kind")));
            for (UUID administrator : staffing.administrators(request.tenantId())) {
                notices.queue(administrator, Mailer.Kind.ADMINISTRATION_ALERT, null, 1, clock.instant());
            }
            return Result.done("restrictionId", id, "remaining", remaining(request, subject));
        }

        /** What the person can still do somewhere in the tenant. */
        private List<String> remaining(Request request, UUID subject) {
            Delegation now = staffing.delegation(subject);
            List<String> remaining = new ArrayList<>();
            governance.grantsOfSubject(subject).stream()
                    .filter(held -> request.tenantId().equals(held.tenantId()))
                    .forEach(held -> {
                        Target target = storedReachOf(held.grant()).target();
                        held.grant().usable().stream()
                                .filter(permission -> now.restrictions().stream()
                                        .noneMatch(restriction -> restriction.takes(permission, target)))
                                .forEach(remaining::add);
                    });
            return remaining.stream().distinct().sorted().toList();
        }
    }

    private final class Lift implements ChangeKind {
        private Governance.Restricted found(UUID tenantId, Map<String, String> data) {
            return governance
                    .restriction(UUID.fromString(data.get("restriction")))
                    .filter(restricted -> restricted.tenantId().equals(tenantId) && !restricted.lifted())
                    .orElseThrow(() -> Denied.unseen("RESTRICTION_UNKNOWN"));
        }

        private Delegation.Reach reach(Governance.Restricted restricted) {
            return staffing.reach(restricted.tenantId(), restricted.bookId());
        }

        @Override
        public String name() {
            return "LIFT";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return governance
                    .restriction(UUID.fromString(data.get("restriction")))
                    .map(restricted -> List.of(restricted.subjectId()))
                    .orElse(List.of());
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.CRITICAL;
        }

        @Override
        public boolean judge(Request request) {
            Governance.Restricted restricted = found(request.tenantId(), request.data());
            notSelf(request, restricted.subjectId());
            requireRight(request, "identity:restriction.lift", reach(restricted));
            return true;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            Governance.Restricted restricted = found(request.tenantId(), request.data());
            approvers.require(request, approver, reach(restricted), restricted.subjectId(), null, true);
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            return staffing.holdsAdministrativeGrant(
                    found(tenantId, request.data()).subjectId(), tenantId);
        }

        @Override
        public boolean stated(Request request, UUID tenantId) {
            return statements.stands(
                    request, tenantId, found(tenantId, request.data()).subjectId());
        }

        @Override
        public Result apply(Request request) {
            Governance.Restricted restricted = found(request.tenantId(), request.data());
            statements.spend(request, request.tenantId(), restricted.subjectId());
            governance.lift(restricted.id(), clock.instant());
            governance.raiseVersion(request.tenantId());
            subjectFact(
                    request,
                    "StaffRestrictionLifted",
                    restricted.subjectId(),
                    Map.of("restriction", restricted.id().toString()));
            return Result.done();
        }
    }

    private static Set<String> words(String list) {
        return list.isBlank() ? Set.of() : Set.of(list.trim().split(" +"));
    }

    private final class WriteRole implements ChangeKind {
        @Override
        public String name() {
            return "ROLE";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of();
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.CRITICAL;
        }

        private Governance.Role next(Request request) {
            UUID existing = request.id("role");
            Governance.Role before = existing == null
                    ? null
                    : governance
                            .role(existing)
                            .filter(role -> request.tenantId().equals(role.tenantId()))
                            .orElseThrow(() -> Denied.unseen("ROLE_UNKNOWN"));
            String name = before == null ? request.text("name") : before.name();
            if (name.isBlank() || name.length() > 100) {
                throw Denied.invalid("ROLE_INVALID");
            }
            return new Governance.Role(
                    before == null ? null : before.id(),
                    before == null ? 1 : before.version() + 1,
                    request.tenantId(),
                    name,
                    before == null ? Boolean.parseBoolean(request.text("independent")) : before.independent(),
                    false,
                    Set.of(),
                    words(request.text("usable")),
                    words(request.text("delegable")),
                    false);
        }

        @Override
        public boolean judge(Request request) {
            if (request.tenantId() == null) {
                throw Denied.invalid("SCOPE_INVALID");
            }
            Delegation.Reach tenant = Delegation.Reach.tenant(request.tenantId());
            requireRight(request, "identity:role.write", tenant);
            Governance.Role role = next(request);
            Set<String> names = Staffing.all(role);
            Map<String, Permission> catalog = staffing.catalog(names);
            if (names.isEmpty()
                    || catalog.size() != names.size()
                    || names.contains("identity:tenant-admin.appoint")
                    || catalog.values().stream()
                            .anyMatch(permission -> !permission.audiences().contains("STAFF")
                                    || (role.independent() && permission.writes()))) {
                throw Denied.invalid("ROLE_INVALID");
            }
            if (!staffing.delegation(request.requester()).gives(names, tenant, null)) {
                throw Denied.forbidden("BEYOND_OWN");
            }
            return true;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            approvers.require(request, approver, Delegation.Reach.tenant(request.tenantId()), null, null, false);
        }

        /** A new version changes no grant. */
        @Override
        public Result apply(Request request) {
            Governance.Role role = next(request);
            UUID id = role.id() == null ? UUID.randomUUID() : role.id();
            governance.saveRole(
                    new Governance.Role(
                            id,
                            role.version(),
                            role.tenantId(),
                            role.name(),
                            role.independent(),
                            false,
                            Set.of(),
                            role.usable(),
                            role.delegable(),
                            false),
                    clock.instant());
            records.authority(
                    request.call(),
                    request.epoch(),
                    request.requester(),
                    "RoleWritten",
                    "Role",
                    id,
                    role.version(),
                    request.tenantId(),
                    Map.of());
            return Result.done("roleId", id, "version", role.version());
        }
    }

    private final class WithdrawRole implements ChangeKind {
        private Governance.Role found(Request request) {
            return governance
                    .role(request.id("role"))
                    .filter(role ->
                            request.tenantId() != null && request.tenantId().equals(role.tenantId()))
                    .filter(role -> !role.withdrawn())
                    .orElseThrow(() -> Denied.unseen("ROLE_UNKNOWN"));
        }

        @Override
        public String name() {
            return "ROLE_WITHDRAW";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of();
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.NORMAL;
        }

        @Override
        public boolean judge(Request request) {
            Governance.Role role = found(request);
            requireRight(request, "identity:role.withdraw", Delegation.Reach.tenant(request.tenantId()));
            return Staffing.all(role).stream()
                    .anyMatch(name -> name.startsWith("identity:") || name.endsWith(".approve"));
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            approvers.require(request, approver, Delegation.Reach.tenant(request.tenantId()), null, null, false);
        }

        @Override
        public Result apply(Request request) {
            Governance.Role role = found(request);
            governance.withdraw(role.id(), clock.instant());
            governance.raiseVersion(request.tenantId());
            records.authority(
                    request.call(),
                    request.epoch(),
                    request.requester(),
                    "RoleWithdrawn",
                    "Role",
                    role.id(),
                    role.version(),
                    request.tenantId(),
                    Map.of());
            return Result.done();
        }
    }
}
