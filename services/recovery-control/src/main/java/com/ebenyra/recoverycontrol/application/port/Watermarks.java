package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.Participant;
import java.time.Instant;
import java.util.Set;

/** The highest watermark that each service has reported, and when it last asked for a lease. */
public interface Watermarks {

    /** Returns the highest watermark seen from the service, which never decreases. */
    long observe(Participant service, long watermark, long gateEpoch, Instant now);

    Set<Participant> seenSince(Instant since);
}
