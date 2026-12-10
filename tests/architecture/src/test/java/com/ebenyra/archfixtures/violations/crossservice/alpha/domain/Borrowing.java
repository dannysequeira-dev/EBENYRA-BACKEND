package com.ebenyra.archfixtures.violations.crossservice.alpha.domain;

import com.ebenyra.archfixtures.violations.crossservice.beta.domain.Internal;

public final class Borrowing {

    public long read(Internal internal) {
        return internal.value();
    }
}
