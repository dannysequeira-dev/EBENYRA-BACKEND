package com.ebenyra.tenancypolicy.adapter.out.authority;

import com.ebenyra.tenancypolicy.application.port.AdministratorDirectory;
import java.util.OptionalInt;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** S02 is not connected yet: no deployed book can meet the condition of two usable administrators. */
@Component
public class UnconnectedAdministratorDirectory implements AdministratorDirectory {

    @Override
    public Count usable(UUID tenantId) {
        return new Count(OptionalInt.empty(), System.nanoTime());
    }
}
