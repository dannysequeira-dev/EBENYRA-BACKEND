package com.ebenyra.playeraccount.adapter.in.web;

import static com.ebenyra.playeraccount.adapter.in.web.Requests.required;
import static com.ebenyra.playeraccount.adapter.in.web.Requests.workload;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.infrastructure.platform.Caller;
import com.ebenyra.playeraccount.application.WitnessService;
import com.ebenyra.playeraccount.application.WorkloadService;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What other services ask, each with the permission of its own credential. */
@RestController
@RequestMapping("/internal/v1/player-accounts")
public class WorkloadController {

    public record EligibilityRequest(UUID tenantId, UUID bookId, String operation) {}

    public record Clearing(String statement, String firstSignature, String secondSignature) {}

    private final WorkloadService accounts;
    private final WitnessService witness;

    public WorkloadController(WorkloadService accounts, WitnessService witness) {
        this.accounts = accounts;
        this.witness = witness;
    }

    @GetMapping("/lookup")
    public Map<String, Object> lookup(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam UUID tenantId,
            @RequestParam UUID bookId,
            @RequestParam UUID subjectId) {
        return accounts.lookup(workload(caller), tenantId, bookId, subjectId);
    }

    @PostMapping("/{id}/eligibility")
    public Map<String, Object> eligibility(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @PathVariable UUID id,
            @RequestBody EligibilityRequest request) {
        return accounts.eligibility(
                workload(caller),
                required(request.tenantId(), "tenantId"),
                required(request.bookId(), "bookId"),
                id,
                request.operation());
    }

    @GetMapping("/facts")
    public Map<String, Object> facts(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller,
            @RequestParam(required = false) Long epoch,
            @RequestParam(defaultValue = "0") long after) {
        return accounts.facts(workload(caller), epoch, after);
    }

    /** Asked by S02 after a restore. */
    @GetMapping("/subject-security")
    public WitnessService.SubjectSecurity subjectSecurity(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestParam(required = false) UUID after) {
        return witness.subjectSecurity(workload(caller), after);
    }

    @PostMapping("/witness/clearing")
    public Map<String, String> clear(
            @RequestAttribute(Caller.ATTRIBUTE) Caller caller, @RequestBody Clearing clearing) {
        if (!caller.has("players:witness.clear")) {
            throw Problem.forbidden();
        }
        witness.lift(clearing.statement(), clearing.firstSignature(), clearing.secondSignature());
        return Map.of("status", "CLEARED");
    }
}
