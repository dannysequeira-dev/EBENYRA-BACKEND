package com.ebenyra.archfixtures.modular.compliant.domain.service.ports.dataaccess;

import com.ebenyra.archfixtures.modular.compliant.domain.core.entities.Counter;
import com.ebenyra.archfixtures.modular.compliant.domain.core.valueobjects.CounterId;

public interface CounterRepository {

    /** A type of the port's signature, not a port of its own. */
    record Stored(long total) {}

    Counter find(CounterId id);

    Stored store(Counter counter);
}
