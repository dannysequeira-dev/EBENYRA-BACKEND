package com.ebenyra.infrastructure.delegatedcontext;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The key set of S02: its public keys, its present epoch and its time. */
@FunctionalInterface
public interface KeySource {

    /** @param keys public JWKs */
    record Answer(long epoch, Instant time, List<Map<String, Object>> keys) {
        public Answer {
            keys = List.copyOf(keys);
        }
    }

    /** @throws RuntimeException when there is no usable answer */
    Answer fetch();
}
