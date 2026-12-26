package com.ebenyra.experiencequery.application.port;

/** Where this view stands in the facts of S14. */
public interface FeedPosition {

    String CONSUMER = "experience-query-board-1";

    /** Makes the consumer recover: it rebuilds and then reads on from the end, never older facts. */
    void forget();
}
