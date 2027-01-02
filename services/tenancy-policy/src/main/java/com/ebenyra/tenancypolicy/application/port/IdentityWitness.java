package com.ebenyra.tenancypolicy.application.port;

/** What S01 keeps about S02. */
public interface IdentityWitness {

    record State(
            long epoch, long number, String digest, int strikes, boolean flagged, long factsEpoch, long factsAfter) {}

    State state();

    /** Locks the state for the transaction. */
    State lock();

    void seen(long epoch, long number, String digest);

    void differed(int strikes, boolean flag);

    void facts(IdentitySource.Facts page);

    void recovery(IdentitySource.Recovery recovery);
}
