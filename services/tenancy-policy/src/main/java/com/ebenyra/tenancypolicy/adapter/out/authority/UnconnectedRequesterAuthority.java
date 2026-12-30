package com.ebenyra.tenancypolicy.adapter.out.authority;

import com.ebenyra.tenancypolicy.application.port.RequesterAuthority;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** S02 is not connected yet: nobody can be confirmed, so no two-person change is executed by a deployment. */
@Component
public class UnconnectedRequesterAuthority implements RequesterAuthority {

    @Override
    public Answer ask(String requester, String permission, UUID tenantId, UUID bookId) {
        return new Answer(Decision.UNKNOWN, System.nanoTime());
    }
}
