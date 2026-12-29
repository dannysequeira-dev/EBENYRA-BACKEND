package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.UUID;

/** The fact of a changed board, written in the transaction of the change. */
public interface BoardFacts {

    void changed(Scope scope, UUID eventId, EventBoard board);

    /** The authority of a board was extended without any change of the board. */
    void renewed(Scope scope, UUID eventId, long renewal, EventBoard board);

    enum Change {
        OPENED,
        RESUMED,
        SUSPENDED,
        CLOSED
    }

    /** The offer of a market changed; the price is the publication it points to. */
    void offered(Scope scope, Change change, PricedMarket price, Offer offer);

    /** States the main line of a family whenever it or the markets known to belong to it change. */
    void mainLine(Scope scope, FamilyMainLine line);
}
