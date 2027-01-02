package com.ebenyra.marketpublication.adapter.in.web;

import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.marketpublication.domain.Attribution;

/** What a caller needs by the direction of a command, and who is behind it. */
final class Directions {

    private Directions() {}

    /** Taking off and suspending only protect. Whoever may put on may also take off. */
    static void requireWithdraw(Caller caller) {
        if (!caller.has("board:withdraw")) {
            caller.require("board:write");
        }
    }

    static Attribution by(Originator originator) {
        return originator == null
                ? null
                : new Attribution(
                        originator.kind(), originator.subject(), originator.decisionId(), originator.grantVersion());
    }
}
