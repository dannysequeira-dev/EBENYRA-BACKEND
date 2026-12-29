package com.ebenyra.pricingengine.domain.service.ports.dataaccess;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;
import java.util.Optional;

/** The immutable policy versions of a scope; the newest one is in force. */
public interface PolicyRepository {

    Optional<PolicyView> current(Scope scope);

    /** False when the version exists already. */
    boolean append(Scope scope, PolicyView policy, String actor, String reason);
}
