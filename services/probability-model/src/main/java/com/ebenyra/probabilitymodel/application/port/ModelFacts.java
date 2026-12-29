package com.ebenyra.probabilitymodel.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.probabilitymodel.domain.ModelVersion;

/** The facts that this service states, written with the change. Nothing relays them yet. */
public interface ModelFacts {

    void approved(Scope scope, ModelVersion version);

    void retired(Scope scope, ModelVersion version);
}
