package com.ebenyra.infrastructure.messaging;

/** The inbound side of a consumer. It returns when the effect has committed; only then is the delivery taken. */
public interface FactHandler {

    /** The producer whose facts are consumed. */
    String producer();

    /** The name under which the consumer keeps its position. */
    String group();

    /**
     * Brings the state up to date from the owner of the facts, for a position that the log cannot continue. The log end
     * taken before this call is where consumption goes on; a failure keeps the position unset and is tried again.
     */
    void recover();

    void handle(ReceivedFact fact);
}
