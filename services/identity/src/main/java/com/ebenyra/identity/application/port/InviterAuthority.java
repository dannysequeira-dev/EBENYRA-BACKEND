package com.ebenyra.identity.application.port;

import java.util.List;
import java.util.UUID;

/** Whether a member of staff may invite to these grants now. Asked at the invitation and again at the acceptance. */
public interface InviterAuthority {

    /** @param tenantId null for the platform */
    boolean mayInvite(UUID inviter, UUID tenantId, List<String> grants);
}
