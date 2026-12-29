package com.ebenyra.websocketgateway.domain;

import java.util.List;

/** @param resnapshot the position can no longer be continued */
public record Changes(boolean resnapshot, List<Change> changes, String cursor, String asOf) {
    public Changes {
        changes = List.copyOf(changes);
    }
}
