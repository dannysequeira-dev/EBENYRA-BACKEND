package com.ebenyra.recoverycontrol.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.recoverycontrol.application.LeaseService;
import com.ebenyra.recoverycontrol.application.RecoveryPermissions;
import com.ebenyra.recoverycontrol.application.SignedLease;
import com.ebenyra.recoverycontrol.domain.GateReport;
import com.ebenyra.recoverycontrol.domain.Participant;
import java.util.Arrays;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One credential per service, named like it: a service asks and acknowledges only for itself.
 */
@RestController
@RequestMapping("/v1/recovery-control")
public class LeaseController {

    private final LeaseService service;

    public LeaseController(LeaseService service) {
        this.service = service;
    }

    public record Request(String service, String challenge, Long gateEpoch, String gatePhase, Long watermark) {}

    @PostMapping("/leases")
    public SignedLease lease(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Request request) {
        caller.require(RecoveryPermissions.LEASE);
        if (request.service() == null || !request.service().equals(caller.name())) {
            throw Problem.forbidden();
        }
        Participant participant = Participant.of(request.service()).orElseThrow(Problem::forbidden);
        GateReport.GatePhase phase = Arrays.stream(GateReport.GatePhase.values())
                .filter(value -> value.name().equals(request.gatePhase()))
                .findFirst()
                .orElseThrow(() -> Problem.invalid("INVALID_REQUEST", "Unknown gate phase"));
        if (request.gateEpoch() == null || request.watermark() == null) {
            throw Problem.invalid("INVALID_REQUEST", "A lease request reports the gate and the watermark");
        }
        return service.issue(
                new GateReport(participant, request.challenge(), request.gateEpoch(), phase, request.watermark()));
    }
}
