package com.ebenyra.archfixtures.modular.violations.domainsecrets.domain.core.policies;

public final class EnvironmentPolicy {

    public boolean relaxed() {
        return System.getenv("RELAXED") != null;
    }
}
