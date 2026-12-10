package com.ebenyra.archfixtures.violations.adaptercoupling.adapter.in.web;

import com.ebenyra.archfixtures.violations.adaptercoupling.adapter.out.memory.Cache;

public final class CachingEndpoint {

    public long balance() {
        return new Cache().read();
    }
}
