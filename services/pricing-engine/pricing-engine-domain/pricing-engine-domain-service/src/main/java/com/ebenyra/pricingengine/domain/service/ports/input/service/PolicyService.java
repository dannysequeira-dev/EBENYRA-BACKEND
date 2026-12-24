package com.ebenyra.pricingengine.domain.service.ports.input.service;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.PolicyView;

/** The versioned commercial controls of a scope. */
public interface PolicyService {

    /** Activates the next version; the stated version is the one in force that the caller saw, 0 when none. */
    PolicyView activate(Actor caller, Scope scope, long expectedVersion, PolicyView content, String reason);

    PolicyView current(Actor caller, Scope scope);
}
