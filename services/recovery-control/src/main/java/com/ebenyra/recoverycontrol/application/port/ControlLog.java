package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.LogPosition;

/** The append-only, hash-chained record of what the control plane decided. */
public interface ControlLog {

    /** Returns the sequence number of the new entry. */
    long enter(String kind, byte[] body, String actor);

    /** The newest entry. */
    LogPosition latest();
}
