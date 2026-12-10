package com.ebenyra.archfixtures.violations.domaininvoke.domain;

import java.lang.invoke.MethodHandles;

public final class ReflectingRule {

    public Object lookup() {
        return MethodHandles.publicLookup();
    }
}
