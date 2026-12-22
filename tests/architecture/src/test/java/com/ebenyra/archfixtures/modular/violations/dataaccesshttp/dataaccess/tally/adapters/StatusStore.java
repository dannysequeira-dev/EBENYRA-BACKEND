package com.ebenyra.archfixtures.modular.violations.dataaccesshttp.dataaccess.tally.adapters;

import org.springframework.http.HttpStatus;

public final class StatusStore {

    public int stored() {
        return HttpStatus.CREATED.value();
    }
}
