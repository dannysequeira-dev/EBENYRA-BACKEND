package com.ebenyra.identity.application;

import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Mailer;
import com.ebenyra.identity.application.port.Notices;
import com.ebenyra.identity.application.port.Signatures;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.TenantStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The tenant recovery key and recovery administrators (D012-14, T310, T311). */
class RecoveryKinds {

    private static final Delegation.Reach PLATFORM = Delegation.Reach.platform();
    private static final long LONGEST_HOURS = 24;

    private final Staffing staffing;
    private final Governance governance;
    private final Subjects subjects;
    private final Signatures signatures;
    private final Statements statements;
    private final Notices notices;
    private final Records records;
    private final Bootstrap.Settings settings;
    private final Clock clock;

    RecoveryKinds(
            Staffing staffing,
            Governance governance,
            Subjects subjects,
            Signatures signatures,
            Statements statements,
            Notices notices,
            Records records,
            Bootstrap.Settings settings,
            Clock clock) {
        this.staffing = staffing;
        this.governance = governance;
        this.subjects = subjects;
        this.signatures = signatures;
        this.statements = statements;
        this.notices = notices;
        this.records = records;
        this.settings = settings;
        this.clock = clock;
    }

    List<ChangeKind> all() {
        return List.of(new Key(), new Open(), new Appoint());
    }

    /** What the new key, and at a replacement the old one, signs. */
    static String challenge(Bootstrap.Settings settings, UUID tenantId, String fingerprint) {
        return "ebenyra-tenant-recovery-key/1\nenvironment=" + settings.environment() + "\ndeployment="
                + settings.deployment() + "\ntenant=" + tenantId + "\nfingerprint=" + fingerprint;
    }

    private void twoOfThePlatform(ChangeKind.Request request, UUID approver) {
        if (approver.equals(request.requester()) || !staffing.may(approver, "identity:change.approve", PLATFORM)) {
            throw Denied.forbidden("NOT_AN_APPROVER");
        }
    }

    private static void requireTenant(UUID tenantId) {
        if (tenantId == null) {
            throw Denied.invalid("SCOPE_INVALID");
        }
    }

    /**
     * Registered by two platform administrators with a proof of possession; replaced with a signature of the old key and
     * two usable Tenant Administrators. The platform cannot replace a lost key.
     */
    private final class Key implements ChangeKind {
        @Override
        public String name() {
            return "KEY";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return List.of();
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.CRITICAL;
        }

        /** The key that S01 saw, when the restored store holds none as new. */
        private Optional<Governance.WitnessedKey> behind(UUID tenantId) {
            int held = governance
                    .recoveryKey(tenantId)
                    .map(Governance.RecoveryKey::version)
                    .orElse(0);
            return governance.witnessedKey(tenantId).filter(seen -> seen.version() > held);
        }

        private String fingerprint(Request request) {
            try {
                String key = request.text("publicKey");
                Base64.getDecoder().decode(key);
                return Digests.sha256Hex(key);
            } catch (IllegalArgumentException invalid) {
                throw Denied.invalid("KEY_INVALID");
            }
        }

        private boolean tenantAdministrator(Request request, UUID person) {
            return staffing.administrators(request.tenantId()).contains(person);
        }

        @Override
        public boolean judge(Request request) {
            requireTenant(request.tenantId());
            // A tenant that S01 never published has no key.
            staffing.reach(request.tenantId(), (UUID) null);
            String fingerprint = fingerprint(request);
            String challenge = challenge(settings, request.tenantId(), fingerprint);
            String one = request.text("holderOne").trim();
            String two = request.text("holderTwo").trim();
            if (settings.environment().isBlank()
                    || one.isEmpty()
                    || two.isEmpty()
                    || one.equals(two)
                    || !fingerprint.equals(request.text("fingerprint"))
                    || !signatures.verifies(
                            request.text("publicKey"), challenge, request.data().get("possession"))) {
                throw Denied.invalid("KEY_INVALID");
            }
            var current = governance.recoveryKey(request.tenantId());
            var seen = behind(request.tenantId());
            if (seen.isPresent() && !seen.get().fingerprint().equals(fingerprint)) {
                // After a restore only the key that S01 saw last can be registered again.
                throw Denied.conflict("KEY_NOT_WITNESSED");
            }
            if (current.isEmpty() || seen.isPresent()) {
                if (!staffing.may(request.requester(), "identity:recovery.attest", PLATFORM)) {
                    throw Denied.forbidden("NO_AUTHORITY");
                }
            } else if (!tenantAdministrator(request, request.requester())
                    || !signatures.verifies(
                            current.get().publicKey(), challenge, request.data().get("previous"))) {
                throw Denied.forbidden("REPLACEMENT_REFUSED");
            }
            return true;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            if (governance.recoveryKey(request.tenantId()).isEmpty()
                    || behind(request.tenantId()).isPresent()) {
                twoOfThePlatform(request, approver);
            } else if (approver.equals(request.requester()) || !tenantAdministrator(request, approver)) {
                throw Denied.forbidden("NOT_AN_APPROVER");
            }
        }

        @Override
        public Result apply(Request request) {
            int version = behind(request.tenantId())
                    .map(Governance.WitnessedKey::version)
                    .orElseGet(() -> governance
                                    .recoveryKey(request.tenantId())
                                    .map(Governance.RecoveryKey::version)
                                    .orElse(0)
                            + 1);
            String fingerprint = fingerprint(request);
            governance.storeKey(
                    new Governance.RecoveryKey(
                            request.tenantId(),
                            version,
                            request.text("publicKey"),
                            fingerprint,
                            request.text("holderOne").trim(),
                            request.text("holderTwo").trim()),
                    request.requester(),
                    request.approver(),
                    clock.instant());
            records.authority(
                    request.call(),
                    request.epoch(),
                    request.requester(),
                    "TenantRecoveryKeyRegistered",
                    "Tenant",
                    request.tenantId(),
                    version,
                    request.tenantId(),
                    Map.of("fingerprint", fingerprint));
            return Result.done("version", version, "fingerprint", fingerprint);
        }
    }

    /** Two platform administrators give two recovery administrators, for at most a day, when fewer than two remain. */
    private final class Open implements ChangeKind {
        private List<UUID> appointees(Map<String, String> data) {
            return List.of(UUID.fromString(data.get("first")), UUID.fromString(data.get("second")));
        }

        private List<Governance.Held> revoked(UUID tenantId, Map<String, String> data) {
            String list = data.getOrDefault("revoke", "");
            return list.isBlank()
                    ? List.of()
                    : Arrays.stream(list.trim().split(" +"))
                            .map(id -> governance
                                    .grant(UUID.fromString(id))
                                    .filter(held -> tenantId.equals(held.tenantId())
                                            && held.grant().scope() == Grant.Scope.TENANT)
                                    .orElseThrow(() -> Denied.unseen("GRANT_UNKNOWN")))
                            .toList();
        }

        @Override
        public String name() {
            return "RECOVERY_OPEN";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            List<UUID> all = new ArrayList<>(appointees(data));
            revoked(tenantId, data).forEach(held -> all.add(held.subjectId()));
            return all;
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.CRITICAL;
        }

        @Override
        public boolean protective(Request request) {
            return true;
        }

        private long hours(Request request) {
            try {
                long hours = Long.parseLong(request.text("hours"));
                if (hours >= 1 && hours <= LONGEST_HOURS) {
                    return hours;
                }
            } catch (NumberFormatException invalid) {
                // refused below
            }
            throw Denied.invalid("EXPIRY_INVALID");
        }

        @Override
        public boolean judge(Request request) {
            requireTenant(request.tenantId());
            hours(request);
            List<UUID> appointees = appointees(request.data());
            if (!staffing.may(request.requester(), "identity:recovery.attest", PLATFORM)) {
                throw Denied.forbidden("NO_AUTHORITY");
            }
            if (request.text("reason").isBlank()
                    || appointees.get(0).equals(appointees.get(1))
                    || appointees.contains(request.requester())
                    || !appointees.stream().allMatch(staffing::active)) {
                throw Denied.invalid("RECOVERY_INVALID");
            }
            if (staffing.administrators(request.tenantId()).size() >= 2) {
                throw Denied.conflict("ADMINISTRATORS_EXIST");
            }
            Instant now = clock.instant();
            if (governance.grantsOf(request.tenantId()).stream()
                    .anyMatch(held -> Staffing.RECOVERY_ADMINISTRATOR.equals(held.roleId())
                            && held.grant().inForce(now))) {
                throw Denied.conflict("RECOVERY_OPEN");
            }
            revoked(request.tenantId(), request.data());
            return true;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            if (appointees(request.data()).contains(approver)) {
                throw Denied.forbidden("SELF_APPROVAL");
            }
            twoOfThePlatform(request, approver);
        }

        @Override
        public Result apply(Request request) {
            Instant now = clock.instant();
            Instant until = now.plus(Duration.ofHours(hours(request)));
            List<UUID> former = governance.holders(request.tenantId()).stream()
                    .filter(person -> staffing.holdsAdministrativeGrant(person, request.tenantId()))
                    .toList();
            revoked(request.tenantId(), request.data()).forEach(held -> governance.revoke(held.id(), now));
            for (UUID person : appointees(request.data())) {
                GrantSpec spec = new GrantSpec(Staffing.RECOVERY_ADMINISTRATOR, Grant.Scope.TENANT, null, until);
                governance.giveGrant(
                        person,
                        request.tenantId(),
                        spec,
                        1,
                        request.epoch(),
                        request.requester(),
                        request.approver(),
                        now);
                long version = subjects.change(
                        person, subjects.find(person).orElseThrow().state());
                records.authority(
                        request.call(),
                        request.epoch(),
                        request.requester(),
                        "RecoveryAdministratorGiven",
                        "Subject",
                        person,
                        version,
                        request.tenantId(),
                        Map.of("reason", request.text("reason")));
            }
            governance.raiseVersion(request.tenantId());
            former.forEach(person -> notices.queue(person, Mailer.Kind.ADMINISTRATION_ALERT, null, 0, now));
            return Result.done("expiresAt", until.toString());
        }
    }

    /**
     * Two recovery administrators appoint the persons that the tenant recovery authority named, with the Tenant
     * Administrator template without an end: the one exception to the limit of validity.
     */
    private final class Appoint implements ChangeKind {
        private List<TenantStatement.Appointee> named(Map<String, String> data) {
            return TenantStatement.parse(data.get("statement"))
                    .map(TenantStatement::appointees)
                    .orElseThrow(() -> Denied.invalid("STATEMENT_INVALID"));
        }

        @Override
        public String name() {
            return "APPOINT";
        }

        @Override
        public Collection<UUID> subjects(UUID tenantId, Map<String, String> data) {
            return named(data).stream()
                    .map(TenantStatement.Appointee::subjectId)
                    .toList();
        }

        @Override
        public Permission.Risk risk() {
            return Permission.Risk.CRITICAL;
        }

        private void requireRecoverer(Request request, UUID person) {
            if (named(request.data()).stream()
                    .anyMatch(appointee -> appointee.subjectId().equals(person))) {
                throw Denied.forbidden("SELF_APPROVAL");
            }
            if (!staffing.may(person, "identity:tenant-admin.appoint", Delegation.Reach.tenant(request.tenantId()))) {
                throw Denied.forbidden("NO_AUTHORITY");
            }
        }

        @Override
        public boolean judge(Request request) {
            requireTenant(request.tenantId());
            requireRecoverer(request, request.requester());
            for (TenantStatement.Appointee appointee : named(request.data())) {
                if (!staffing.active(appointee.subjectId())
                        || !statements.stands(request, request.tenantId(), appointee.subjectId())) {
                    throw Denied.forbidden("STATEMENT_REFUSED");
                }
                if (staffing.holdsAdministrativeGrant(appointee.subjectId(), request.tenantId())) {
                    throw Denied.conflict("ALREADY_ADMINISTRATOR");
                }
            }
            return true;
        }

        @Override
        public void judgeSecond(Request request, UUID approver) {
            if (approver.equals(request.requester())) {
                throw Denied.forbidden("SELF_APPROVAL");
            }
            requireRecoverer(request, approver);
        }

        @Override
        public boolean revivesAdministration(Request request, UUID tenantId) {
            return true;
        }

        @Override
        public boolean stated(Request request, UUID tenantId) {
            return named(request.data()).stream()
                    .allMatch(appointee -> statements.stands(request, tenantId, appointee.subjectId()));
        }

        @Override
        public Result apply(Request request) {
            Instant now = clock.instant();
            for (TenantStatement.Appointee appointee : named(request.data())) {
                statements.spend(request, request.tenantId(), appointee.subjectId());
                UUID person = appointee.subjectId();
                governance.giveGrant(
                        person,
                        request.tenantId(),
                        new GrantSpec(Staffing.TENANT_ADMINISTRATOR, Grant.Scope.TENANT, null, null),
                        1,
                        request.epoch(),
                        request.requester(),
                        request.approver(),
                        now);
                staffing.requireCompatible(person, request.tenantId());
                long version = subjects.change(
                        person, subjects.find(person).orElseThrow().state());
                records.authority(
                        request.call(),
                        request.epoch(),
                        request.requester(),
                        "GrantGiven",
                        "Subject",
                        person,
                        version,
                        request.tenantId(),
                        Map.of("role", Staffing.TENANT_ADMINISTRATOR.toString()));
            }
            // The recovery ends when two usable administrators exist.
            if (staffing.administrators(request.tenantId()).size() >= 2) {
                governance.grantsOf(request.tenantId()).stream()
                        .filter(held -> Staffing.RECOVERY_ADMINISTRATOR.equals(held.roleId()))
                        .forEach(held -> governance.revoke(held.id(), now));
            }
            governance.raiseVersion(request.tenantId());
            return Result.done();
        }
    }
}
