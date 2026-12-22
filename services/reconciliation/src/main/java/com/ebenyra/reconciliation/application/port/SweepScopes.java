package com.ebenyra.reconciliation.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.List;

/**
 * The scopes that a schedule runs. There is no inventory of scopes in the owners, so this is an explicit list from the
 * deployment. A scope that is not listed is not examined, and a sweep never says otherwise.
 */
public interface SweepScopes {

    /** The scopes in a stable order, without duplicates. */
    List<Scope> scopes();
}
