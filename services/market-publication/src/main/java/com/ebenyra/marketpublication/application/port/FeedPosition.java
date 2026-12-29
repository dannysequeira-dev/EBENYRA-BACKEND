package com.ebenyra.marketpublication.application.port;

/** Where this service stands in the facts that it consumes. */
public interface FeedPosition {

    String CONSUMER = "market-publication-board-1";

    String MARKETS = "market-publication-markets-1";

    String PRICES = "market-publication-prices-1";

    /** Makes each consumer recover: it reconciles with the owner and reads on from the end. */
    void forget();
}
