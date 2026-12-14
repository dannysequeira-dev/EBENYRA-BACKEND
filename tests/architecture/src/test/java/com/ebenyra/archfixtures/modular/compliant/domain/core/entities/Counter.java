package com.ebenyra.archfixtures.modular.compliant.domain.core.entities;

import com.ebenyra.archfixtures.modular.compliant.domain.core.valueobjects.CounterId;

public record Counter(CounterId id, long total) {

    public Counter incremented() {
        return new Counter(id, total + 1);
    }
}
