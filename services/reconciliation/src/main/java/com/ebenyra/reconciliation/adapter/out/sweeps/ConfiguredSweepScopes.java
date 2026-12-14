package com.ebenyra.reconciliation.adapter.out.sweeps;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.reconciliation.application.port.SweepScopes;
import java.util.LinkedHashSet;
import java.util.List;

/** The scopes that the deployment lists. Nothing here looks for more. */
public final class ConfiguredSweepScopes implements SweepScopes {

    private final List<Scope> scopes;

    public ConfiguredSweepScopes(List<Scope> scopes) {
        this.scopes = List.copyOf(new LinkedHashSet<>(scopes));
    }

    @Override
    public List<Scope> scopes() {
        return scopes;
    }
}
