package com.ebenyra.recoverycontrol.adapter.out.clock;

import com.ebenyra.recoverycontrol.application.port.ControlClock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

/** The clock of the host, to the precision that the database keeps. */
@Component
public class SystemControlClock implements ControlClock {

    @Override
    public Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }
}
