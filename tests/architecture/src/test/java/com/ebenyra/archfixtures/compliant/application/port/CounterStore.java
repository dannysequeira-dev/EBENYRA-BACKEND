package com.ebenyra.archfixtures.compliant.application.port;

import com.ebenyra.archfixtures.compliant.domain.Counter;

public interface CounterStore {

    Counter load();

    void save(Counter counter);
}
