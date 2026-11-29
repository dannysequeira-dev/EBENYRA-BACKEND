package com.ebenyra.archfixtures.violations.cycle.first;

import com.ebenyra.archfixtures.violations.cycle.second.Pong;

public final class Ping {

    public int depth(Pong other) {
        return other == null ? 0 : 1;
    }
}
