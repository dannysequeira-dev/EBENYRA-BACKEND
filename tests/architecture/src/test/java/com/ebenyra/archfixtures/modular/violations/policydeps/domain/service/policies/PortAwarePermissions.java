package com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.policies;

import com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.ports.output.PolicyNotifier;

public final class PortAwarePermissions {

    public String of(PolicyNotifier notifier) {
        return "permission:" + notifier;
    }
}
