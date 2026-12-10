package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.Participant;

/** What an operator sees of a watermark regression. It never changes a decision. */
public interface RegressionMetrics {

    /** A lease was refused because the watermark of the service is behind its floor. */
    void refused(Participant service);

    /** A lease was issued to the service, so that no regression stands for it in the open epoch. */
    void cleared(Participant service);
}
