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

    /**
     * Told once consumption has reached the log end taken after {@link #recover()}. Until then a consumer that serves
     * what it recovered stays closed, and {@link #whole()} may answer false.
     */
    default void caughtUp() {}

    /**
     * Blocks what a fact that could not be applied is about, when the fact proves which event that is. Answers false
     * when it cannot, and then nothing is consumed until the consumer recovers.
     */
    boolean blockEvent(ReceivedFact fact);

    /** Blocks everything this consumer states, until it recovers. */
    void blockAll();

    /**
     * Whether the state matches what the position says was applied. A recovery that did not finish leaves it unwhole,
     * and then the position is not continued from. A deliberate block is whole: only a recovery asked for releases it.
     */
    boolean whole();
}
