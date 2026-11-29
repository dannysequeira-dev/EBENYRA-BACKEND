package com.ebenyra.archfixtures.violations.cycle.second;

import com.ebenyra.archfixtures.violations.cycle.first.Ping;

public final class Pong {

    public int depth(Ping other) {
        return other == null ? 0 : 1;
    }
}
