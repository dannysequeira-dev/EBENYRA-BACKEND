package com.ebenyra.marketpublication.application;

import com.ebenyra.common.domain.identity.RequestHash;
import com.ebenyra.marketpublication.domain.Attribution;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The receipt hash of a command. A command of a person includes who it was, so that a key is answered to that person
 * only; a command without one keeps the hash that earlier receipts were written with.
 */
final class Hashes {

    private Hashes() {}

    static String of(Attribution by, Object... fields) {
        List<Object> all = new ArrayList<>(Arrays.asList(fields));
        if (by != null) {
            all.add("originator");
            all.add(by.kind());
            all.add(by.reference());
        }
        return RequestHash.of(all.toArray());
    }
}
