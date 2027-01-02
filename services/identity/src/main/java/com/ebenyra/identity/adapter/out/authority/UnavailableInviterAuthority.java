package com.ebenyra.identity.adapter.out.authority;

import com.ebenyra.identity.application.port.InviterAuthority;
import java.util.List;
import java.util.UUID;

/** No authority can be asked before the grants of C3: nobody may invite, and no invitation of a person is accepted. */
public final class UnavailableInviterAuthority implements InviterAuthority {

    @Override
    public boolean mayInvite(UUID inviter, UUID tenantId, List<String> grants) {
        return false;
    }
}
