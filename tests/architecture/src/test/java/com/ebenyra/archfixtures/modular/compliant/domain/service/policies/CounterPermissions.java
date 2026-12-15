package com.ebenyra.archfixtures.modular.compliant.domain.service.policies;

/** The permission names that the inbound code and the use cases share. */
public final class CounterPermissions {

    private CounterPermissions() {}

    public static String of(String action) {
        return "counter:" + action;
    }
}
