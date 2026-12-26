package com.ebenyra.marketpublication.application.port;

/** Where this service stands in the facts of S07. */
public interface FeedPosition {

    String CONSUMER = "market-publication-board-1";

    /** Makes the consumer recover: it reconciles with the owner and reads on from the end. */
    void forget();
}
