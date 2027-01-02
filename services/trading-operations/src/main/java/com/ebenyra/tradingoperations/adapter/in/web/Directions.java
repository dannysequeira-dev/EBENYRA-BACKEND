package com.ebenyra.tradingoperations.adapter.in.web;

import com.ebenyra.infrastructure.delegatedcontext.Originator;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.tradingoperations.domain.Attribution;

/** What a caller needs by the direction of a command, and who is behind it. */
final class Directions {

    private Directions() {}

    /** Suspending, locking and stopping only protect. Whoever may instruct may also protect. */
    static void requireProtect(Caller caller) {
        if (!caller.has("trading:protect")) {
            caller.require("trading:instruct");
        }
    }

    static Attribution by(Originator originator) {
        return originator == null
                ? null
                : new Attribution(
                        originator.kind(), originator.subject(), originator.decisionId(), originator.grantVersion());
    }
}
