package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.application.port.Access;
import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.application.port.Journal;
import com.ebenyra.identity.application.port.Subjects;
import com.ebenyra.identity.domain.Assurance;
import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.Grant;
import com.ebenyra.identity.domain.GrantSpec;
import com.ebenyra.identity.domain.Permission;
import com.ebenyra.identity.domain.SubjectState;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who of staff may do what, judged from the grants as they are now. Used under the lock of the tenant, so that what is
 * counted does not change before the commit.
 */
public class Staffing {

    static final UUID PLATFORM_ADMINISTRATOR = template("a001");
    static final UUID TENANT_ADMINISTRATOR = template("a010");
    static final UUID RECOVERY_ADMINISTRATOR = template("a0f0");

    private static UUID template(String code) {
        return UUID.fromString("00000000-0000-4000-8000-00000000" + code);
    }

    private final Access access;
    private final Governance governance;
    private final Subjects subjects;
    private final Authorization authorization;
    private final Directory directory;
    private final Journal journal;
    private final Clock clock;

    public Staffing(
            Access access,
            Governance governance,
            Subjects subjects,
            Authorization authorization,
            Directory directory,
            Journal journal,
            Clock clock) {
        this.access = access;
        this.governance = governance;
        this.subjects = subjects;
        this.authorization = authorization;
        this.directory = directory;
        this.journal = journal;
        this.clock = clock;
    }

    /** An active member of staff with a second factor. */
    boolean active(UUID subjectId) {
        return subjectId != null
                && subjects.find(subjectId)
                        .filter(subject -> subject.state() == SubjectState.ACTIVE
                                && subject.realmId()
                                        .equals(subjects.staffRealm().id()))
                        .isPresent()
                && authorization.enrolled(subjectId) != Assurance.L1;
    }

    Delegation delegation(UUID subjectId) {
        return new Delegation(
                access.grants(subjectId),
                access.restrictions(subjectId),
                clock.instant(),
                journal.epochs().security());
    }

    /** Active, with a second factor, and holding the permission over the whole scope. */
    boolean may(UUID subjectId, String permission, Delegation.Reach reach) {
        return active(subjectId) && delegation(subjectId).uses(permission, reach);
    }

    List<UUID> administrators(UUID tenantId) {
        return governance.holders(tenantId).stream()
                .filter(subject -> active(subject) && delegation(subject).administers(tenantId))
                .sorted()
                .toList();
    }

    /** The mark of D012-14: a book was activated once, or two usable administrators existed. */
    boolean marked(UUID tenantId) {
        if (governance.marked(tenantId)) {
            return true;
        }
        if (directory.everActivated(tenantId)) {
            governance.mark(tenantId, clock.instant());
            return true;
        }
        return false;
    }

    /** The scope of a grant in a tenant, or in the platform for null. */
    Delegation.Reach reach(UUID tenantId, GrantSpec spec) {
        if ((spec.scope() == Grant.Scope.PLATFORM) != (tenantId == null)) {
            throw Denied.invalid("SCOPE_INVALID");
        }
        if (spec.scope() != Grant.Scope.BOOK) {
            return new Delegation.Reach(spec.scope(), tenantId, null, spec.operatorId());
        }
        return reach(tenantId, spec.bookId());
    }

    /** A book of the tenant as the directory states it, or the tenant itself for null. */
    Delegation.Reach reach(UUID tenantId, UUID bookId) {
        if (bookId == null) {
            return Delegation.Reach.tenant(tenantId);
        }
        var book = directory
                .book(bookId)
                .filter(found -> found.tenantId().equals(tenantId))
                .orElseThrow(() -> Denied.unseen("SCOPE_UNKNOWN"));
        return new Delegation.Reach(Grant.Scope.BOOK, tenantId, bookId, book.operatorId());
    }

    /**
     * As {@link #reach(UUID, UUID)}, for taking away. Where the directory cannot be read, the stored identifiers count:
     * grants of the tenant or of all its books still contain the book, grants of an operator do not.
     */
    Delegation.Reach storedReach(UUID tenantId, UUID bookId) {
        try {
            return reach(tenantId, bookId);
        } catch (Problem unavailable) {
            return new Delegation.Reach(Grant.Scope.BOOK, tenantId, bookId, null);
        }
    }

    /** The role as it may be granted in this scope of this tenant. */
    Governance.Role grantable(UUID tenantId, GrantSpec spec) {
        Governance.Role role = governance.role(spec.roleId()).orElseThrow(() -> Denied.unseen("ROLE_UNKNOWN"));
        boolean here = role.system()
                ? role.scopes().contains(spec.scope())
                : tenantId != null && tenantId.equals(role.tenantId()) && spec.scope() != Grant.Scope.PLATFORM;
        if (!here || role.withdrawn() || RECOVERY_ADMINISTRATOR.equals(role.id())) {
            throw Denied.forbidden("ROLE_NOT_HERE");
        }
        return role;
    }

    static Set<String> all(Governance.Role role) {
        Set<String> all = new HashSet<>(role.usable());
        all.addAll(role.delegable());
        return all;
    }

    Map<String, Permission> catalog(Set<String> names) {
        return access.catalog(List.copyOf(names));
    }

    /** Whether one person alone may give it (contracts/permissions.md, "Two-person actions"). */
    boolean critical(Governance.Role role, Grant.Scope scope) {
        return scope == Grant.Scope.PLATFORM
                || scope == Grant.Scope.TENANT
                || scope == Grant.Scope.ALL_BOOKS
                || scope == Grant.Scope.OPERATOR_BOOKS
                || catalog(all(role)).values().stream().anyMatch(Permission::twoPersons);
    }

    /** Whether a grant of this role in this scope is an administrative grant. */
    static boolean administrative(Governance.Role role, Grant.Scope scope) {
        return (scope == Grant.Scope.TENANT || scope == Grant.Scope.PLATFORM)
                && (role.usable().contains("identity:grant.write")
                        || role.usable().contains("identity:change.approve"));
    }

    boolean holdsAdministrativeGrant(UUID subjectId, UUID tenantId) {
        return governance.grantsOfSubject(subjectId).stream()
                .anyMatch(held -> java.util.Objects.equals(held.tenantId(), tenantId)
                        && (held.grant().scope() == Grant.Scope.TENANT
                                || held.grant().scope() == Grant.Scope.PLATFORM)
                        && (held.grant().usable().contains("identity:grant.write")
                                || held.grant().usable().contains("identity:change.approve")));
    }

    /**
     * May this person give this grant: the permission for the act over the scope, and every permission of the role as
     * delegable for at least its validity. The platform appoints the first administrators of a tenant that has no mark.
     */
    void requireGiver(UUID giver, UUID tenantId, GrantSpec spec, String permission) {
        Governance.Role role = grantable(tenantId, spec);
        Delegation.Reach reach = reach(tenantId, spec);
        Instant now = clock.instant();
        if (spec.expiresAt() != null && !spec.expiresAt().isAfter(now)) {
            throw Denied.invalid("EXPIRY_INVALID");
        }
        if (!active(giver)) {
            throw Denied.forbidden("GIVER_NOT_ACTIVE");
        }
        Delegation own = delegation(giver);
        if (own.uses(permission, reach) && own.gives(all(role), reach, spec.expiresAt())) {
            return;
        }
        boolean first = tenantId != null
                && TENANT_ADMINISTRATOR.equals(role.id())
                && own.uses(permission, Delegation.Reach.platform())
                && !marked(tenantId)
                && administrators(tenantId).size() < 2;
        if (!first) {
            throw Denied.forbidden("BEYOND_OWN");
        }
    }

    /** The grants that would stand together: write and approve of models, and an auditor who writes. */
    void requireCompatible(UUID subjectId, UUID tenantId) {
        List<Grant> grants = access.grants(subjectId).stream()
                .filter(grant -> grant.inForce(clock.instant()) && java.util.Objects.equals(grant.tenantId(), tenantId))
                .toList();
        boolean auditor = grants.stream().anyMatch(Grant::independent);
        for (Grant grant : grants) {
            if (auditor
                    && !grant.independent()
                    && catalog(grant.usable()).values().stream().anyMatch(Permission::writes)) {
                throw Denied.conflict("INCOMPATIBLE_GRANT");
            }
            if (grant.usable().contains("models:write") && overlapsApproval(grant, grants)) {
                throw Denied.conflict("INCOMPATIBLE_GRANT");
            }
        }
    }

    private static boolean overlapsApproval(Grant write, List<Grant> grants) {
        List<Grant> approvals = new ArrayList<>(grants);
        approvals.removeIf(grant -> !grant.usable().contains("models:approve"));
        return approvals.stream()
                .anyMatch(approve -> Delegation.contains(write, Delegation.Reach.of(approve))
                        || Delegation.contains(approve, Delegation.Reach.of(write)));
    }
}
