package com.ebenyra.infrastructure.messaging;

/** The inbound side of a consumer. It returns when the effect has committed; only then is the delivery taken. */
public interface FactHandler {

    /** The producer whose facts are consumed. */
    String producer();

    /** The consumer group, one per consuming service and projection generation. */
    String group();

    void handle(ReceivedFact fact);
}
