package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.Offer;
import java.util.UUID;

/** The fact of a changed board, written in the transaction of the change. */
public interface BoardFacts {

    void changed(Scope scope, UUID eventId, EventBoard board);

    /** A market of a profile was opened at a price version, or suspended. */
    void offered(Scope scope, UUID profileId, UUID marketId, Offer offer);
}
