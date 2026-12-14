package com.ebenyra.archfixtures.modular.violations.stereotype.domain.service.services;

import org.springframework.stereotype.Service;

@Service
public final class AnnotatedServiceImpl {

    public long value() {
        return 1;
    }
}
