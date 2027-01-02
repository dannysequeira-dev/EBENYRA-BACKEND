package com.ebenyra.identity.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a witness holds of the security of subjects (ADR-032): S01 of staff, S03 of players. Read after a restore, outside
 * any transaction.
 */
public interface SubjectSecuritySource {

    /** @param next the subject to read after, or null when this is the last page */
    record Page(List<Fact> facts, UUID next, List<Key> keys, List<UUID> marks, Witness witness) {
        public Page {
            facts = List.copyOf(facts);
            keys = List.copyOf(keys);
            marks = List.copyOf(marks);
        }
    }

    /**
     * How far the copy of the witness reaches.
     *
     * @param number the last number of the security chain that S01 witnessed; 0 when it witnessed none
     * @param copiedAt when the copy last reached the end of what S02 held, or null when it never did
     * @param alarm whether S01 holds that the history of S02 differs from what it witnessed
     */
    record Witness(long epoch, long number, long factsEpoch, long factsPosition, Instant copiedAt, boolean alarm) {}

    record Fact(UUID subjectId, String type, long epoch, long position) {}

    record Key(UUID tenantId, int version, String fingerprint) {}

    /** Fails when the witness is unconfigured or does not answer: the import then stays pending. */
    Page read(UUID after);
}
