package com.ebenyra.tenancypolicy.application.port;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What S01 reads from S02 to witness it. An answer that cannot be had throws; it is no evidence of anything. */
public interface IdentitySource {

    /** @param digestAt empty when S02 does not have the number that was asked about */
    record Chain(long epoch, long number, String digest, String digestAt) {}

    record Fact(long position, UUID subjectId, String type, Instant occurredAt) {}

    record Facts(long epoch, long nextAfter, List<Fact> facts) {
        public Facts {
            facts = List.copyOf(facts);
        }
    }

    record Key(UUID tenantId, int version, String publicKey, String fingerprint) {}

    record Mark(UUID tenantId, Instant markedAt) {}

    record Recovery(List<Key> keys, List<Mark> marks) {
        public Recovery {
            keys = List.copyOf(keys);
            marks = List.copyOf(marks);
        }
    }

    Chain chain(long number);

    /**
     * @param epoch null from the start
     * @return null when the position is of another epoch
     */
    Facts staffSecurity(Long epoch, long after);

    Recovery tenantRecovery();
}
