package com.ebenyra.archfixtures.modular.violations.coreframework.domain.core.entities;

import org.springframework.util.StringUtils;

public final class SpringAwareCounter {

    public boolean named(String name) {
        return StringUtils.hasText(name);
    }
}
