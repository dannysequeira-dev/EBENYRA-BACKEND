package com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.policies;

import com.ebenyra.archfixtures.modular.violations.policydeps.domain.core.valueobjects.PolicyValue;

public final class CoreAwarePermissions {

    public String of(PolicyValue value) {
        return "permission:" + value;
    }
}
