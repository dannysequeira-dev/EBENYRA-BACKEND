package com.ebenyra.archfixtures.violations.domainframework.domain;

import org.springframework.stereotype.Component;

@Component
public final class SpringAwareRule {

    public boolean allows(long amount) {
        return amount > 0;
    }
}
