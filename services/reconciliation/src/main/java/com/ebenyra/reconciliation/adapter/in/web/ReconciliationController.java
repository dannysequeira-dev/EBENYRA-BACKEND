package com.ebenyra.reconciliation.adapter.in.web;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.reconciliation.application.ReconciliationService;
import com.ebenyra.reconciliation.domain.Discrepancy;
import com.ebenyra.reconciliation.domain.ReconciliationRun;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operational API. A run is synchronous; scheduling and thresholds await ADR-010. */
@RestController
@RequestMapping("/v1/reconciliation")
public class ReconciliationController {

    private final ReconciliationService service;

    public ReconciliationController(ReconciliationService service) {
        this.service = service;
    }

    public record RunRequest(UUID tenantId, UUID bookId) {}

    public record Discrepancies(List<Discrepancy> discrepancies) {
        public Discrepancies {
            discrepancies = List.copyOf(discrepancies);
        }
    }

    @PostMapping("/runs")
    public ReconciliationRun run(@RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody RunRequest request) {
        caller.require("reconciliation:run");
        return service.run(caller.scope(request.tenantId(), request.bookId()), caller.name());
    }

    /**
     * @param incidentId the incident that the run serves
     * @param checkpointSequence the checkpoint that was restored, or 0 when nothing was
     */
    public record RecoveryRunRequest(UUID tenantId, UUID bookId, UUID incidentId, Long checkpointSequence) {}

    /**
     * A run for a recovery, which states its own evidence and hands it to the control plane. The
     * answer says whether the control plane kept it.
     */
    @PostMapping("/recovery-runs")
    public ReconciliationService.RecoveryRunResult recoveryRun(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody RecoveryRunRequest request) {
        caller.require("reconciliation:run");
        if (request.incidentId() == null || request.checkpointSequence() == null || request.checkpointSequence() < 0) {
            throw Problem.invalid("INVALID_REQUEST", "A recovery run names its incident and checkpoint");
        }
        return service.recoveryRun(
                caller.scope(request.tenantId(), request.bookId()),
                caller.name(),
                request.incidentId(),
                request.checkpointSequence());
    }

    @GetMapping("/runs/{runId}")
    public ReconciliationRun get(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID runId,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId) {
        caller.require("reconciliation:read");
        return service.find(caller.scope(tenantId, bookId), runId).orElseThrow(Problem::notFound);
    }

    @GetMapping("/discrepancies")
    public Discrepancies discrepancies(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam(defaultValue = "100") int limit) {
        caller.require("reconciliation:read");
        if (limit < 1 || limit > 500) {
            throw Problem.invalid("INVALID_REQUEST", "The limit must be between 1 and 500");
        }
        return new Discrepancies(service.discrepancies(caller.scope(tenantId, bookId), limit));
    }
}
