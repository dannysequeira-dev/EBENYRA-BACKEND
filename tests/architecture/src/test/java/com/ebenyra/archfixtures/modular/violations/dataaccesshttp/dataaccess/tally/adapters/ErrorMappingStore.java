package com.ebenyra.archfixtures.modular.violations.dataaccesshttp.dataaccess.tally.adapters;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.infrastructure.platform.HttpErrors;

public final class ErrorMappingStore {

    public String status(ErrorKind kind) {
        return HttpErrors.status(kind).toString();
    }
}
