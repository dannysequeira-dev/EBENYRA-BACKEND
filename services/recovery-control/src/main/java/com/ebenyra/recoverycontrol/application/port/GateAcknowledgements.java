package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Which services have reported which gate phase for an incident. */
public interface GateAcknowledgements {

    /** The first report counts; repeating it changes nothing. */
    void keep(UUID incident, GateReport report, Instant now);

    Set<Participant> reported(UUID incident, GateReport.GatePhase phase);
}
