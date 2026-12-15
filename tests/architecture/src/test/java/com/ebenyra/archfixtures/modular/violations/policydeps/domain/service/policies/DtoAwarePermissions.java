package com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.policies;

import com.ebenyra.archfixtures.modular.violations.policydeps.domain.service.dto.response.PolicyDto;

public final class DtoAwarePermissions {

    public String of(PolicyDto dto) {
        return "permission:" + dto;
    }
}
