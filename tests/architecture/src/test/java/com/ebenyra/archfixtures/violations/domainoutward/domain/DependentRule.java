package com.ebenyra.archfixtures.violations.domainoutward.domain;

import com.ebenyra.archfixtures.violations.domainoutward.application.OuterUseCase;

public final class DependentRule {

    public boolean allows(OuterUseCase useCase) {
        return useCase.limit() > 0;
    }
}
