package com.ebenyra.recoverycontrol.application;

import java.util.List;

/**
 * What an authority renders into its approval, with the evidence itself, so that it can compute the
 * digest again instead of trusting the control plane for it.
 *
 * @param evidenceDocument the exact text whose SHA-256 is {@code evidenceDigest}
 */
public record IncidentBinding(
        String environment,
        String deployment,
        String incidentId,
        long epoch,
        long checkpointSequence,
        String checkpointDigest,
        String evidenceDigest,
        String controlHead,
        int trustVersion,
        String evidenceDocument,
        List<Item> items) {

    /** @param statement Base64 of the submitted bytes */
    public record Item(String kind, String key, String digest, String statement) {}

    public IncidentBinding {
        items = List.copyOf(items);
    }
}
