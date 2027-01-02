package com.ebenyra.playeraccount.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What S03 keeps about S02. */
public interface IdentityWitness {

    record State(
            long epoch, long number, String digest, int strikes, boolean flagged, long factsEpoch, long factsAfter) {}

    State state();

    State lock();

    void seen(long epoch, long number, String digest);

    void differed(int strikes, boolean flag);

    void anchor(long epoch, long number, String digest);

    /** Ends the alarm by a statement; false when the statement was used before. */
    boolean dismiss(UUID statementId);

    void caughtUp();

    Instant copiedAt();

    void facts(IdentitySource.Facts page);

    /** The latest of each kind of fact of the next subjects after this one, in the order of their identifiers. */
    List<Copied> copies(UUID after, int subjects);

    record Copied(UUID subjectId, String type, long epoch, long position) {}
}
