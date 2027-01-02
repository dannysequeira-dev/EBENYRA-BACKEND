package com.ebenyra.identity.application;

import com.ebenyra.identity.application.port.Governance;
import com.ebenyra.identity.domain.Delegation;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Who may be the second person (contracts/permissions.md). Never the requester, never the person who gains. Where a
 * tenant has no other eligible approver, the platform may approve a change of a grant or restriction of staff.
 */
class Approvers {

    private static final String APPROVE = "identity:change.approve";

    private final Staffing staffing;
    private final Governance governance;

    Approvers(Staffing staffing, Governance governance) {
        this.staffing = staffing;
        this.governance = governance;
    }

    /**
     * @param gains the person whom the change gives something, or null
     * @param loses the person who only loses by it: may approve, but nobody has to wait for them
     * @param platformToo whether the platform may stand in for a tenant without an eligible approver
     */
    void require(
            ChangeKind.Request request,
            UUID approver,
            Delegation.Reach reach,
            UUID gains,
            UUID loses,
            boolean platformToo) {
        require(request, approver, reach, gains, loses, platformToo, Set.of());
    }

    /** @param excluded persons who count for nothing here, not even as another approver of the tenant */
    void require(
            ChangeKind.Request request,
            UUID approver,
            Delegation.Reach reach,
            UUID gains,
            UUID loses,
            boolean platformToo,
            Set<UUID> excluded) {
        if (approver.equals(request.requester()) || approver.equals(gains) || excluded.contains(approver)) {
            throw Denied.forbidden("SELF_APPROVAL");
        }
        if (staffing.may(approver, APPROVE, reach)) {
            return;
        }
        boolean stands = platformToo
                && request.tenantId() != null
                && staffing.may(approver, APPROVE, Delegation.Reach.platform())
                && governance.holders(request.tenantId()).stream()
                        .noneMatch(other -> !other.equals(request.requester())
                                && !excluded.contains(other)
                                && !Objects.equals(other, gains)
                                && !Objects.equals(other, loses)
                                && staffing.may(other, APPROVE, reach));
        if (!stands) {
            throw Denied.forbidden("NOT_AN_APPROVER");
        }
    }
}
