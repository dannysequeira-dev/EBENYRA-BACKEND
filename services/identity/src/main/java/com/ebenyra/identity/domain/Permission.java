package com.ebenyra.identity.domain;

import java.util.Set;

/**
 * One name of the catalog with its attributes (contracts/permissions.md).
 *
 * @param states the usable states of the book, or of the tenant for a permission of tenant scope, in which it works
 * @param twoPersons whether a holder can request, approve or carry out a part of a two-person action
 */
public record Permission(
        String name,
        Set<String> audiences,
        Set<ScopeKind> scopeKinds,
        Risk risk,
        Set<String> states,
        boolean twoPersons) {

    public enum Risk {
        READ,
        NORMAL,
        SENSITIVE,
        CRITICAL
    }

    public Permission {
        audiences = Set.copyOf(audiences);
        scopeKinds = Set.copyOf(scopeKinds);
        states = Set.copyOf(states);
    }

    public boolean writes() {
        return risk != Risk.READ;
    }
}
