package com.ebenyra.archfixtures.modular.violations.crossservice.alpha.domain.core.entities;

import com.ebenyra.archfixtures.modular.violations.crossservice.beta.domain.core.entities.Internal;

public final class Borrowing {

    public long read(Internal internal) {
        return internal.value();
    }
}
