package com.ebenyra.identity.application.port;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The chained directory of S01, one page at a time. */
public interface DirectorySource {

    record Change(long position, String recordType, UUID recordId, Map<String, String> record, String digest) {
        public Change {
            record = Map.copyOf(record);
        }
    }

    record Page(
            long epoch,
            List<Change> changes,
            long nextAfter,
            long watermark,
            String afterDigest,
            String watermarkDigest) {
        public Page {
            changes = List.copyOf(changes);
        }
    }

    /** The position is of another epoch: read again from the start. */
    final class PositionExpired extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /**
     * @param epoch null for the first page of a new copy
     * @param until null for the page that fixes the watermark
     */
    Page read(Long epoch, long after, Long until);
}
