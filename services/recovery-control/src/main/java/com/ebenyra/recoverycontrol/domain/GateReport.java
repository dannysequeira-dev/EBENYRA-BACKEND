package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.regex.Pattern;

/**
 * What a service says when it asks for a lease: the state of its gate as it was committed before the
 * request, its watermark, and a challenge that the answer must echo.
 */
public record GateReport(Participant service, String challenge, long gateEpoch, GatePhase gatePhase, long watermark) {

    private static final Pattern CHALLENGE = Pattern.compile("[0-9a-f]{32,64}");

    public enum GatePhase {
        OPEN,
        FENCED,
        REASSERTING
    }

    public GateReport {
        if (challenge == null || !CHALLENGE.matcher(challenge).matches() || gateEpoch < 0 || watermark < 0) {
            throw Problem.invalid("INVALID_REQUEST", "A lease request has a fresh challenge and a valid gate");
        }
    }
}
