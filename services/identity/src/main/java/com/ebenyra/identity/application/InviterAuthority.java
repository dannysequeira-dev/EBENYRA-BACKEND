package com.ebenyra.identity.application;

import com.ebenyra.identity.domain.Delegation;
import com.ebenyra.identity.domain.GrantSpec;
import java.util.List;
import java.util.UUID;

/**
 * Whether an invitation may still give its grants. Asked at the acceptance, under the lock of the tenant, of the inviter
 * and of the approver: both are judged from their grants, each active and with a second factor
 * (contracts/identity.md, "Invitation").
 */
public class InviterAuthority {

    private final Staffing staffing;

    public InviterAuthority(Staffing staffing) {
        this.staffing = staffing;
    }

    /**
     * @param approver null when the invitation needed no second person
     * @param tenantId null for the platform
     */
    boolean mayInvite(UUID inviter, UUID approver, UUID tenantId, List<String> grants) {
        try {
            for (String text : grants) {
                GrantSpec spec = GrantSpec.decode(text);
                staffing.requireGiver(inviter, tenantId, spec, "identity:staff.invite");
                if (staffing.critical(staffing.grantable(tenantId, spec), spec.scope())
                        && !approves(approver, tenantId, staffing.reach(tenantId, spec))) {
                    return false;
                }
            }
            return true;
        } catch (Denied denied) {
            return false;
        }
    }

    /** The approver of the tenant, or the platform that stood in for it. */
    private boolean approves(UUID approver, UUID tenantId, Delegation.Reach reach) {
        return approver != null
                && (staffing.may(approver, "identity:change.approve", reach)
                        || (tenantId != null
                                && staffing.may(approver, "identity:change.approve", Delegation.Reach.platform())));
    }
}
