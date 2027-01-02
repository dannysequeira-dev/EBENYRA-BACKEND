package com.ebenyra.identity.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.identity.domain.SourceAddress;

/**
 * What the calling workload states about a request.
 *
 * @param source the network address of the person as the gateway saw it; kept only as a keyed digest and a coarse prefix
 */
public record Call(String presenter, String correlation, String source) {

    /** The network that limits count. A request that guesses, hashes or sends mail is refused without one. */
    String network() {
        return SourceAddress.network(source)
                .orElseThrow(() -> Problem.invalid("SOURCE_REQUIRED", "The source address is missing or invalid"));
    }

    String coarseSource() {
        return SourceAddress.coarse(source);
    }
}
