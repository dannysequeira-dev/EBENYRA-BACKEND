package com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.policies;

import com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.services.PolicyHelper;

public final class ServiceAwarePermissions {

    public String of(PolicyHelper helper) {
        return "permission:" + helper;
    }
}
