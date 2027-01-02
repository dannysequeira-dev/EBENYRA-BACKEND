package com.ebenyra.identity.application.port;

import java.util.List;
import java.util.UUID;

/** What S01 holds of the security of staff (ADR-032), read after a restore. Asked outside any transaction. */
public interface SubjectSecuritySource {

    /** @param next the subject to read after, or null when this is the last page */
    record Page(List<Fact> facts, UUID next, List<Key> keys, List<UUID> marks) {
        public Page {
            facts = List.copyOf(facts);
            keys = List.copyOf(keys);
            marks = List.copyOf(marks);
        }
    }

    record Fact(UUID subjectId, String type, long epoch, long position) {}

    record Key(UUID tenantId, int version, String fingerprint) {}

    /** Fails when S01 is unconfigured or does not answer: the service then stays closed. */
    Page read(UUID after);
}
