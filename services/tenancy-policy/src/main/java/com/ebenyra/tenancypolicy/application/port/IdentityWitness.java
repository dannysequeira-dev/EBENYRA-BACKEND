package com.ebenyra.tenancypolicy.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What S01 keeps about S02. */
public interface IdentityWitness {

    record State(
            long epoch, long number, String digest, int strikes, boolean flagged, long factsEpoch, long factsAfter) {}

    State state();

    /** Locks the state for the transaction. */
    State lock();

    void seen(long epoch, long number, String digest);

    void differed(int strikes, boolean flag);

    /** A declared recovery: the new history is witnessed from here, and an alarm ends. */
    void anchor(long epoch, long number, String digest);

    /** Ends the alarm by a statement; false when the statement was used before. */
    boolean dismiss(UUID statementId);

    /** The copy reached the end of what S02 held. */
    void caughtUp();

    /** When the copy last reached the end, or null when it never did. */
    Instant copiedAt();

    void facts(IdentitySource.Facts page);

    void recovery(IdentitySource.Recovery recovery);

    /** The latest of each kind of fact of the next subjects after this one, in the order of their identifiers. */
    List<Copied> copies(UUID after, int subjects);

    List<Witnessed> witnessedKeys();

    List<UUID> witnessedMarks();

    record Copied(UUID subjectId, String type, long epoch, long position) {}

    record Witnessed(UUID tenantId, int version, String fingerprint) {}
}
